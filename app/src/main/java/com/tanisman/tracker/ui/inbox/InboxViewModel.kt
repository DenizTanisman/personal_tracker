package com.tanisman.tracker.ui.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.data.db.entity.ItemEntity
import com.tanisman.tracker.data.repo.CaptureQuota
import com.tanisman.tracker.data.repo.ConfigRepository
import com.tanisman.tracker.data.repo.ItemRepository
import com.tanisman.tracker.data.repo.Outcome
import com.tanisman.tracker.data.repo.Priority
import com.tanisman.tracker.data.repo.SOURCE_MANUAL
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/**
 * The storage list (M3, flow C8).
 *
 * Four groups: dated items first because a deadline outranks a priority, then
 * high, medium and low. Low is collapsed by default — it is the group that
 * grows without bound, and an inbox that opens onto two hundred rows is one
 * nobody opens.
 */
@HiltViewModel
class InboxViewModel @Inject constructor(
    private val items: ItemRepository,
    private val config: ConfigRepository,
    private val db: com.tanisman.tracker.data.db.TrackerDatabase,
    private val links: com.tanisman.tracker.data.repo.LinkRepository,
    private val search: com.tanisman.tracker.data.repo.SearchRepository,
) : ViewModel() {

    /** One priority band inside a folder. Collapsible in the UI. */
    data class Bucket(val kind: BucketKind, val items: List<ItemEntity>)

    enum class BucketKind(val label: String) {
        DATED("Tarihli"),
        HIGH("Yüksek"),
        MEDIUM("Orta"),
        LOW("Düşük"),
    }

    /** A subtopic folder, or the topic's own items when [name] is null. */
    data class Folder(val name: String?, val buckets: List<Bucket>) {
        val count: Int get() = buckets.sumOf { it.items.size }
    }

    /**
     * A topic folder: its subtopic folders, then whatever the topic holds
     * directly.
     *
     * Items with no topic at all land in one folder named `null`, rendered as
     * "Konusuz". They are not hidden — an item nobody filed is exactly the one
     * most likely to be forgotten.
     */
    data class TopicFolder(
        val name: String?,
        val folders: List<Folder>,
        /**
         * Pinned with a diamond. Sits above everything else whatever the sort
         * is set to — a folder you reach for every day should not move because
         * a different one gained an item.
         */
        val favourite: Boolean = false,
    ) {
        val count: Int get() = folders.sumOf { it.count }
    }

    /** How folders are ordered. Favourites are pinned above whichever is chosen. */
    enum class FolderSort(val wire: String, val label: String) {
        ALPHA("alpha", "A→Z"),
        RECENT("recent", "Son düzenlenen"),
        ;

        companion object {
            fun from(wire: String?) = entries.firstOrNull { it.wire == wire } ?: ALPHA
        }
    }

    data class Groups(
        val topics: List<TopicFolder> = emptyList(),
        val untriaged: List<ItemEntity> = emptyList(),
        /**
         * Every high-priority item, dated ones included.
         *
         * The bands above are *display* groups — a dated item is shown under
         * "Tarihli" instead — but the quota counts priorities, not groups.
         */
        val highTotal: Int = 0,
        val quota: Int = 7,
        val decayedCount: Int = 0,
        val sort: FolderSort = FolderSort.ALPHA,
    ) {
        val total: Int get() = topics.sumOf { it.count }
    }

    private val decayed = MutableStateFlow(0)
    private val sort = MutableStateFlow(FolderSort.ALPHA)

    init {
        viewModelScope.launch { sort.value = FolderSort.from(config.load().inboxSort) }
    }

    /**
     * Change the folder order.
     *
     * Persisted through the config, which is event-sourced like everything
     * else, so the choice survives the projection being dropped and replayed.
     */
    fun setSort(next: FolderSort) {
        sort.value = next
        viewModelScope.launch {
            val current = config.current()
            config.save(current.copy(inboxSort = next.wire))
        }
    }

    fun toggleFavourite(topic: String) {
        viewModelScope.launch {
            val existing = db.topics().byName(topic)
            items.setTopicFavourite(topic, !(existing?.favourite ?: false))
        }
    }

    val groups: StateFlow<Groups> = combine(
        // Everything, decided or not. There is no separate undecided pile any
        // more: a capture that answered nothing lands in "Konusuz" like any
        // other item with no topic, and can be finished from its own row.
        // A folder called "Karar bekliyor" was a chore announcing itself, and
        // the way not to have one is to finish the decision at capture.
        items.all(),
        items.pendingTriage(),
        decayed,
        db.topics().allTopics(),
        db.topics().allSubtopics(),
        sort,
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val triaged = values[0] as List<ItemEntity>
        @Suppress("UNCHECKED_CAST")
        val pending = values[1] as List<ItemEntity>
        val decayedCount = values[2] as Int
        @Suppress("UNCHECKED_CAST")
        val allTopics = values[3] as List<com.tanisman.tracker.data.db.entity.TopicEntity>
        @Suppress("UNCHECKED_CAST")
        val allSubtopics =
            values[4] as List<com.tanisman.tracker.data.db.entity.SubtopicEntity>
        val order = values[5] as FolderSort
        val today = LocalDate.now().toString()

        fun bucketsOf(rows: List<ItemEntity>): List<Bucket> {
            val dated = rows.filter { it.expiry != null && it.expiry >= today }
                .sortedBy { it.expiry }
            val datedIds = dated.mapTo(HashSet()) { it.id }
            val rest = rows.filterNot { it.id in datedIds }
            // Newest first inside a band: the thing captured most recently is
            // the thing still in mind.
            fun band(p: Priority) =
                rest.filter { it.priority == p.wire }.sortedByDescending { it.createdAt }
            return listOf(
                Bucket(BucketKind.DATED, dated),
                Bucket(BucketKind.HIGH, band(Priority.HIGH)),
                Bucket(BucketKind.MEDIUM, band(Priority.MEDIUM)),
                Bucket(BucketKind.LOW, band(Priority.LOW)),
            ).filter { it.items.isNotEmpty() }
        }

        // Every folder that exists, not only the ones with something in them.
        // A folder you made and cannot see is a folder you cannot put anything
        // into.
        val byTopic = triaged.groupBy { it.topic } +
            allTopics.filter { t -> triaged.none { it.topic == t.name } }
                .associate { it.name to emptyList<ItemEntity>() }
        val subsByTopic = allSubtopics.groupBy { it.topic }
        val favourites = allTopics.filter { it.favourite }.mapTo(HashSet()) { it.name }
        // "Last edited" for a folder is the most recent touch on anything in
        // it. Falling back to the folder's own last use covers a folder that
        // has been made but not filled — otherwise every empty folder would
        // sort together at the bottom in an arbitrary order.
        val lastTouched = byTopic.mapValues { (topic, rows) ->
            rows.maxOfOrNull { it.lastTouchedAt }
                ?: allTopics.firstOrNull { it.name == topic }?.lastUsedAt
                ?: ""
        }

        val topicFolders = byTopic.entries
            .sortedWith(
                compareBy<Map.Entry<String?, List<ItemEntity>>>(
                    // The unfiled folder is last wherever it would otherwise
                    // fall: it is a holding pen, not a subject.
                    { it.key == null },
                    // Diamonds first, above whichever order is chosen.
                    { it.key !in favourites },
                ).thenComparator { a, b ->
                    when (order) {
                        FolderSort.ALPHA ->
                            (a.key ?: "").compareTo(b.key ?: "", ignoreCase = true)
                        // Most recently touched first.
                        FolderSort.RECENT ->
                            (lastTouched[b.key] ?: "").compareTo(lastTouched[a.key] ?: "")
                    }
                },
            )
            .map { (topic, rows) ->
                val bySub = rows.groupBy { it.subtopic } +
                    subsByTopic[topic].orEmpty()
                        .filter { sub -> rows.none { it.subtopic == sub.name } }
                        .associate { it.name to emptyList<ItemEntity>() }
                val subFolders = bySub.entries
                    .filter { it.key != null }
                    .sortedWith(compareBy({ -it.value.size }, { it.key ?: "" }))
                    .map { (sub, subRows) -> Folder(sub, bucketsOf(subRows)) }
                val loose = bySub[null].orEmpty()
                TopicFolder(
                    name = topic,
                    favourite = topic in favourites,
                    folders = subFolders + if (loose.isNotEmpty()) {
                        listOf(Folder(null, bucketsOf(loose)))
                    } else {
                        emptyList()
                    },
                )
            }

        Groups(
            topics = topicFolders,
            untriaged = pending,
            highTotal = triaged.count { it.priority == Priority.HIGH.wire },
            quota = config.current().highPriorityQuota,
            decayedCount = decayedCount,
            sort = order,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Groups())

    /** The quota sheet's contents when raising an item to high would exceed it. */
    private val _quotaPrompt = MutableStateFlow<CaptureQuota.Exceeded?>(null)
    val quotaPrompt: StateFlow<CaptureQuota.Exceeded?> = _quotaPrompt.asStateFlow()

    private var pendingPromotion: String? = null

    init {
        // C9 — the sweep runs on open and is idempotent for the day.
        viewModelScope.launch { decayed.value = items.runDecaySweep() }
    }

    fun promote(itemId: String) {
        viewModelScope.launch {
            when (val quota = items.checkHighPriorityQuota(excludingItemId = itemId)) {
                is CaptureQuota.Fine -> items.changePriority(itemId, Priority.HIGH)
                is CaptureQuota.Exceeded -> {
                    // The list is full, so something has to give. Which one is
                    // the user's call, never the app's.
                    pendingPromotion = itemId
                    _quotaPrompt.value = quota
                }
            }
        }
    }

    /** The user picked which item drops out of high. */
    fun resolveQuota(demoteItemId: String) {
        val promote = pendingPromotion
        viewModelScope.launch {
            items.changePriority(demoteItemId, Priority.MEDIUM)
            if (promote != null) items.changePriority(promote, Priority.HIGH)
            pendingPromotion = null
            _quotaPrompt.value = null
        }
    }

    fun dismissQuota() {
        pendingPromotion = null
        _quotaPrompt.value = null
    }

    fun setPriority(itemId: String, priority: Priority) {
        if (priority == Priority.HIGH) {
            promote(itemId)
            return
        }
        viewModelScope.launch { items.changePriority(itemId, priority) }
    }

    /**
     * Finish an undecided item in place.
     *
     * The same event a triage session writes. The session is one way to reach
     * this decision, not the only one — and for a single stray item it is the
     * long way round.
     */
    fun decide(item: ItemEntity, outcome: Outcome, keepLink: Boolean) {
        val priority = Priority.entries.firstOrNull { it.wire == item.priority } ?: return
        viewModelScope.launch {
            items.triage(
                id = item.id,
                outcome = outcome,
                topic = item.topic,
                subtopic = item.subtopic,
                priority = priority,
                expiry = item.expiry?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                keepLink = keepLink,
            )
        }
    }

    /** Make a folder, or a folder inside one. */
    fun createFolder(name: String, parent: String? = null) {
        viewModelScope.launch { items.createTopic(name, parent) }
    }

    /**
     * C3 — write a note in the app, filed and decided in one save.
     *
     * When the outcome and priority came with it, the triage event is written
     * here too, so the note never appears in a queue asking what it is. The
     * person who just wrote it knew.
     */
    fun addNote(
        title: String,
        note: String?,
        topic: String?,
        subtopic: String?,
        outcome: Outcome?,
        priority: Priority?,
        expiry: LocalDate?,
    ) {
        viewModelScope.launch {
            val result = items.capture(
                kind = "note",
                url = null,
                why = title,
                source = SOURCE_MANUAL,
                note = note,
                topic = topic,
                subtopic = subtopic,
                priority = priority,
                expiry = expiry,
            )
            val id = result.getOrNull() ?: return@launch
            if (outcome != null && priority != null) {
                items.triage(
                    id = id,
                    outcome = outcome,
                    topic = topic,
                    subtopic = subtopic,
                    priority = priority,
                    expiry = expiry,
                    keepLink = true,
                )
            }
        }
    }

    fun edit(itemId: String, title: String, note: String) {
        viewModelScope.launch { items.edit(itemId, why = title, note = note) }
    }

    fun touch(itemId: String) {
        viewModelScope.launch { items.touch(itemId) }
    }

    fun delete(itemId: String) {
        viewModelScope.launch { items.delete(itemId) }
    }

    /** Rename a folder everywhere at once, or fold it into another (ÜR-11). */
    fun renameFolder(from: String, to: String) {
        viewModelScope.launch { links.renameTopic(from, to) }
    }

    fun mergeFolder(from: String, into: String) {
        viewModelScope.launch { links.mergeTopics(from, into) }
    }

    // ------------------------------------------------------- the second brain

    /**
     * What is open in the detail sheet, and what it is connected to (ÜR-08).
     *
     * Loaded when a note is opened rather than kept for every row: a hundred
     * rows in the inbox would each be asking the database about links nobody
     * is looking at.
     */
    data class LinkState(
        val itemId: String? = null,
        val neighbourhood: com.tanisman.tracker.data.repo.LinkRepository.Neighbourhood =
            com.tanisman.tracker.data.repo.LinkRepository.Neighbourhood(emptyList(), emptyList()),
        val suggestions: List<com.tanisman.tracker.data.repo.LinkRepository.Suggestion> = emptyList(),
        /** Suggestions dismissed in this session only; nothing is written for a "no". */
        val dismissed: Set<String> = emptySet(),
        val picking: Boolean = false,
        val pickerQuery: String = "",
        val pickerResults: List<ItemEntity> = emptyList(),
    )

    private val _linkState = MutableStateFlow(LinkState())
    val linkState: StateFlow<LinkState> = _linkState.asStateFlow()

    fun openLinks(itemId: String) {
        _linkState.update { LinkState(itemId = itemId, dismissed = it.dismissed) }
        refreshLinks(itemId)
    }

    fun closeLinks() {
        _linkState.update { LinkState(dismissed = it.dismissed) }
    }

    private fun refreshLinks(itemId: String) {
        viewModelScope.launch {
            val neighbourhood = links.neighbourhood(itemId)
            val suggestions = links.suggestions(itemId)
                .filter { it.item.id !in _linkState.value.dismissed }
            _linkState.update {
                if (it.itemId != itemId) it
                else it.copy(neighbourhood = neighbourhood, suggestions = suggestions)
            }
        }
    }

    fun link(
        to: String,
        relation: com.tanisman.tracker.data.repo.LinkRepository.Relation,
        why: String? = null,
        origin: String = com.tanisman.tracker.data.repo.LinkRepository.ORIGIN_MANUAL,
    ) {
        val from = _linkState.value.itemId ?: return
        viewModelScope.launch {
            links.link(from = from, to = to, relation = relation, why = why, origin = origin)
            _linkState.update { it.copy(picking = false, pickerQuery = "", pickerResults = emptyList()) }
            refreshLinks(from)
        }
    }

    fun unlink(linkId: String) {
        val from = _linkState.value.itemId ?: return
        viewModelScope.launch {
            links.unlink(linkId)
            refreshLinks(from)
        }
    }

    /** A "no" is remembered for the session and written nowhere: it is not a decision about the note. */
    fun dismissSuggestion(itemId: String) {
        _linkState.update {
            it.copy(
                dismissed = it.dismissed + itemId,
                suggestions = it.suggestions.filterNot { s -> s.item.id == itemId },
            )
        }
    }

    fun openPicker() = _linkState.update { it.copy(picking = true) }

    fun closePicker() = _linkState.update { it.copy(picking = false) }

    fun pickerQuery(query: String) {
        _linkState.update { it.copy(pickerQuery = query) }
        viewModelScope.launch {
            val current = _linkState.value.itemId
            val results = if (query.isBlank()) {
                emptyList()
            } else {
                search.keyword(query, limit = 12).keyword.filter { it.id != current }
            }
            _linkState.update {
                if (it.pickerQuery != query) it else it.copy(pickerResults = results)
            }
        }
    }

    /**
     * Linking to a title that does not exist writes the note first (ÜR-08).
     *
     * With an entity kind it writes a person, an organisation, a project or a
     * concept — which is the same row with `kind = "entity"` (D-100), so the
     * page for Ömer is simply everything linked to Ömer.
     */
    fun linkToNew(
        title: String,
        relation: com.tanisman.tracker.data.repo.LinkRepository.Relation,
        entity: com.tanisman.tracker.data.repo.EntityKind? = null,
    ) {
        val from = _linkState.value.itemId ?: return
        viewModelScope.launch {
            val created = items.capture(
                kind = entity?.let { com.tanisman.tracker.data.repo.KIND_ENTITY } ?: "note",
                url = null,
                why = title,
                source = com.tanisman.tracker.data.repo.SOURCE_MANUAL,
                subtopic = entity?.wire,
            )
            created.getOrNull()?.let { newId ->
                links.link(from = from, to = newId, relation = relation)
                _linkState.update { it.copy(picking = false, pickerQuery = "", pickerResults = emptyList()) }
                refreshLinks(from)
            }
        }
    }
}
