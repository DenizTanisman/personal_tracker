package com.tanisman.tracker.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.tanisman.tracker.data.db.entity.BlockEntity
import com.tanisman.tracker.data.repo.BlockState
import com.tanisman.tracker.data.repo.OffplanCategory
import com.tanisman.tracker.data.repo.hhmmToMinutes

/**
 * The three panels the radial menu opens.
 *
 * Plain Android views rather than Compose: an overlay window has no lifecycle
 * owner of its own, and wiring one up so a composition can run there is a lot
 * of machinery for three small panels that need no state hoisting.
 *
 * Every panel filters obscured touches, and every one is dismissed by tapping
 * the scrim behind it.
 */
object OverlayPanels {

    private const val INK = "#0A1120"
    private const val SURFACE = "#162238"
    private const val SURFACE_HIGH = "#1E2A38"
    private const val TEXT = "#E9EFFA"
    private const val MUTED = "#9FB3D0"
    private const val PRIMARY = "#5AA0FF"
    private const val DONE = "#34D399"
    private const val DEFICIT = "#FF5A5F"
    private const val DEFERRED = "#FB923C"

    /**
     * The block-type stripe, matching the day screen exactly.
     *
     * Duplicated as hex rather than read from `TrackerColors`, because these
     * panels are plain Android views in an overlay window with no Compose theme
     * to resolve a colour against. Kept in the same order as `typeColor` so the
     * two are easy to check against each other.
     */
    private fun typeColour(type: String): String = when (type) {
        "study" -> "#5AA0FF"
        "task" -> "#7DD3FC"
        "routine" -> "#A5B4FC"
        "class" -> "#94A3B8"
        "dorm" -> "#6B7C99"
        "prayer" -> "#2DD4BF"
        "sport" -> "#34D399"
        "meal" -> "#FB923C"
        "social" -> "#FBBF24"
        "film" -> "#A78BFA"
        else -> "#4A5B78"
    }

    /**
     * What the bubble captured, and everything the capture sheet would ask.
     *
     * The overlay used to collect one line and nothing else, which meant every
     * bubble capture arrived at triage with four decisions still to make — and
     * the whole reason for capturing at the bubble is that the context is in
     * your head *now* and gone in an hour. The details section is collapsed by
     * default so the fast path is still one line and a tap.
     *
     * Three quarters of the screen, because the fields do not fit in less and a
     * form you have to scroll one field at a time is a form you abandon.
     */
    fun notePanel(
        context: Context,
        topics: List<String>,
        onSave: (NoteDraft) -> Unit,
        onCancel: () -> Unit,
    ): View {
        val why = EditText(context).apply {
            hint = "Neden kaydediyorsun?"
            setHintTextColor(Color.parseColor(MUTED))
            setTextColor(Color.parseColor(TEXT))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 2
            setBackgroundColor(Color.parseColor(SURFACE_HIGH))
            setPadding(24, 24, 24, 24)
        }
        val note = EditText(context).apply {
            hint = "Not (isteğe bağlı)"
            setHintTextColor(Color.parseColor(MUTED))
            setTextColor(Color.parseColor(TEXT))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(Color.parseColor(SURFACE_HIGH))
            setPadding(24, 24, 24, 24)
        }

        var topic: String? = null
        val topicChips = mutableListOf<TextView>()
        val topicRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        topics.take(6).forEach { name ->
            val chip = chip(context, name, false)
            chip.setOnClickListener {
                topic = if (topic == name) null else name
                topicChips.forEachIndexed { index, view ->
                    styleChip(view, topics.take(6).getOrNull(index) == topic)
                }
            }
            topicChips += chip
            topicRow.addView(chip)
        }

        var outcome: String? = null
        val outcomeLabels = listOf(
            "Görev" to "task",
            "Kaynak" to "reference",
            "Etkinlik" to "event",
            "Fikir" to "idea",
        )
        val outcomeChips = mutableListOf<TextView>()
        val outcomeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        outcomeLabels.forEach { (label, wire) ->
            val chip = chip(context, label, false)
            chip.setOnClickListener {
                outcome = if (outcome == wire) null else wire
                outcomeChips.forEachIndexed { index, view ->
                    styleChip(view, outcomeLabels[index].second == outcome)
                }
            }
            outcomeChips += chip
            outcomeRow.addView(chip)
        }

        var priority: String? = null
        val priorityLabels = listOf("Yüksek" to "high", "Orta" to "medium", "Düşük" to "low")
        val priorityChips = mutableListOf<TextView>()
        val priorityRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        priorityLabels.forEach { (label, wire) ->
            val chip = chip(context, label, false)
            chip.setOnClickListener {
                priority = if (priority == wire) null else wire
                priorityChips.forEachIndexed { index, view ->
                    styleChip(view, priorityLabels[index].second == priority)
                }
            }
            priorityChips += chip
            priorityRow.addView(chip)
        }

        var expiryDays: Int? = null
        val expiryOptions = listOf("Bugün" to 0, "Yarın" to 1, "1 hafta" to 7, "1 ay" to 30)
        val expiryChips = mutableListOf<TextView>()
        val expiryRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        expiryOptions.forEach { (label, days) ->
            val chip = chip(context, label, false)
            chip.setOnClickListener {
                expiryDays = if (expiryDays == days) null else days
                expiryChips.forEachIndexed { index, view ->
                    styleChip(view, expiryOptions[index].second == expiryDays)
                }
            }
            expiryChips += chip
            expiryRow.addView(chip)
        }

        val details = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(sectionLabel(context, "Ne bu?"))
            addView(outcomeRow)
            if (topics.isNotEmpty()) {
                addView(sectionLabel(context, "Konu"))
                addView(topicRow)
            }
            addView(sectionLabel(context, "Öncelik"))
            addView(priorityRow)
            addView(sectionLabel(context, "Son kullanma"))
            addView(expiryRow)
        }

        /*
         * The details area gets an explicit height when it opens.
         *
         * A weight inside a card that wraps its content does nothing — the card
         * grows to fit and the weight has no leftover space to claim — so the
         * chips ended up below the fold with no sign they were there. Fixing the
         * height is what actually gives the panel the three quarters of the
         * screen it is supposed to have.
         */
        val detailHeight = (context.resources.displayMetrics.heightPixels * 0.42f).toInt()
        val detailScroll = ScrollView(context).apply {
            addView(details)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0)
                .apply { setMargins(0, 8, 0, 8) }
        }
        // Says what is still missing, and only after a save was attempted.
        // Marking fields red before the user has tried anything is scolding.
        val missing = TextView(context).apply {
            textSize = 13f
            setTextColor(Color.parseColor(DEFICIT))
            visibility = View.GONE
            setPadding(0, 12, 0, 0)
        }

        val toggle = ghostButton(context, "Detaylar").apply {
            setOnClickListener {
                val opening = details.visibility == View.GONE
                details.visibility = if (opening) View.VISIBLE else View.GONE
                detailScroll.layoutParams =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        if (opening) detailHeight else 0,
                    ).apply { setMargins(0, 8, 0, 8) }
                detailScroll.requestLayout()
                text = if (opening) "Detayları gizle" else "Detaylar"
            }
        }

        /*
         * Save asks for what is missing rather than filing something half-decided.
         *
         * A capture that answers nothing becomes an item sitting in a pile
         * waiting to be decided, and that pile is the thing the user asked to
         * stop seeing. The way to not have a pile is not to hide it — it is to
         * finish the decision while the reason is still in your head, which is
         * the whole reason the bubble exists.
         *
         * The details stay collapsed until they are actually needed, so a
         * capture that already filled them is still two taps.
         */
        val save = primaryButton(context, "Kaydet").apply {
            isEnabled = false
            setOnClickListener {
                val gaps = buildList {
                    if (outcome == null) add("ne olduğunu")
                    if (topic == null && topics.isNotEmpty()) add("konusunu")
                    if (priority == null) add("önceliğini")
                }
                if (gaps.isEmpty()) {
                    onSave(
                        NoteDraft(
                            why = why.text.toString().trim(),
                            note = note.text.toString().trim().ifEmpty { null },
                            topic = topic,
                            priority = priority,
                            expiryInDays = expiryDays,
                            outcome = outcome,
                        ),
                    )
                } else {
                    if (details.visibility == View.GONE) toggle.performClick()
                    missing.text = "Önce ${gaps.joinToString(", ")} seç"
                    missing.visibility = View.VISIBLE
                }
            }
        }
        // The same mandatory-`why` rule as the share sheet: an empty note
        // cannot be saved from here either (C3).
        why.addTextChangedListener(
            object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) {
                    save.isEnabled = !s.isNullOrBlank()
                }

                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            },
        )

        val card = card(context).apply {
            addView(title(context, "Not al"))
            addView(why)
            addView(note)
            addView(missing)
            addView(detailScroll)
            addView(toggle)
            addView(save)
            addView(ghostButton(context, "Vazgeç").apply { setOnClickListener { onCancel() } })
        }
        why.requestFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.showSoftInput(why, InputMethodManager.SHOW_IMPLICIT)
        return scrim(context, card, onCancel, maxHeightRatio = 0.75f)
    }

    /** Everything the note panel collected, in one piece. */
    data class NoteDraft(
        val why: String,
        val note: String?,
        val topic: String?,
        val priority: String?,
        val expiryInDays: Int?,
        val outcome: String?,
    )

    private fun sectionLabel(context: Context, text: String) = TextView(context).apply {
        this.text = text
        textSize = 12f
        setTextColor(Color.parseColor(MUTED))
        setPadding(0, 20, 0, 8)
    }

    fun programPanel(
        context: Context,
        blocks: List<BlockEntity>,
        nowMinutes: Int,
        onComplete: (String) -> Unit,
        onCancel: () -> Unit,
    ): View {
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        if (blocks.isEmpty()) {
            list.addView(
                TextView(context).apply {
                    text = "Bugün için blok yok."
                    setTextColor(Color.parseColor(MUTED))
                    setPadding(0, 16, 0, 16)
                },
            )
        }

        blocks.forEach { block ->
            val start = hhmmToMinutes(block.start)
            val end = start + block.durMin
            val state = BlockState.from(block.state)
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 14, 0, 14)
                addView(
                    TextView(context).apply {
                        text = block.start
                        setTextColor(
                            Color.parseColor(
                                when {
                                    state == BlockState.DONE -> MUTED
                                    nowMinutes in start until end -> PRIMARY
                                    else -> TEXT
                                },
                            ),
                        )
                        typeface = android.graphics.Typeface.MONOSPACE
                        maxLines = 1
                        // In dp, not raw pixels. Fixed at 130px the column was
                        // 43dp on this screen and "05:06" wrapped onto two
                        // lines, which made every row in the panel twice as
                        // tall as it needed to be.
                        width = context.dp(56)
                    },
                )
                // The type stripe, the same colour the day screen uses. Without
                // it every row in the bubble looked identical and the panel was
                // a wall of text you had to read rather than scan.
                addView(
                    View(context).apply {
                        setBackgroundColor(Color.parseColor(typeColour(block.type)))
                        layoutParams = LinearLayout.LayoutParams(
                            context.dp(3),
                            context.dp(22),
                        ).apply { setMargins(0, 0, context.dp(8), 0) }
                    },
                )
                addView(
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams =
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        addView(
                            TextView(context).apply {
                                text = block.title
                                setTextColor(
                                    Color.parseColor(
                                        when {
                                            state == BlockState.DONE -> MUTED
                                            state == BlockState.MISSED -> DEFICIT
                                            state.isDeferred -> DEFERRED
                                            nowMinutes in start until end -> PRIMARY
                                            else -> TEXT
                                        },
                                    ),
                                )
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            },
                        )
                        // State is never colour alone here either: the word is
                        // what a colour-blind reader gets, and what everyone
                        // else reads faster than a hue.
                        val note = when {
                            state == BlockState.DONE -> "bitti"
                            state == BlockState.MISSED -> "kaçtı"
                            state == BlockState.CARRIED -> "dünden"
                            state == BlockState.SNOOZED -> "ertelendi"
                            nowMinutes in start until end ->
                                "şimdi · ${end - nowMinutes} dk kaldı"
                            start > nowMinutes && start - nowMinutes <= 60 ->
                                "${start - nowMinutes} dk sonra"
                            else -> null
                        }
                        if (note != null) {
                            addView(
                                TextView(context).apply {
                                    text = note
                                    textSize = 12f
                                    setTextColor(
                                        Color.parseColor(
                                            when {
                                                state == BlockState.MISSED -> DEFICIT
                                                state.isDeferred -> DEFERRED
                                                nowMinutes in start until end -> PRIMARY
                                                else -> MUTED
                                            },
                                        ),
                                    )
                                },
                            )
                        }
                    },
                )
                // The tick is the only control here. Editing belongs in the app,
                // where there is room to see what an edit affects (M12.8).
                if (state != BlockState.DONE && block.type != "prayer") {
                    addView(
                        TextView(context).apply {
                            text = "✓"
                            textSize = 20f
                            setTextColor(Color.parseColor(DONE))
                            setPadding(24, 0, 8, 0)
                            setOnClickListener { onComplete(block.id) }
                        },
                    )
                }
            }
            list.addView(row)
        }

        val card = card(context).apply {
            addView(title(context, "Bugünün programı"))
            addView(
                ScrollView(context).apply { addView(list) },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f,
                ).apply { setMargins(0, 12, 0, 12) },
            )
            addView(ghostButton(context, "Kapat").apply { setOnClickListener { onCancel() } })
        }
        return scrim(context, card, onCancel, maxHeightRatio = 0.7f)
    }

    /** Density-independent pixels, because a panel built in raw px is a panel
     * that fits on one phone. */
    private fun Context.dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    /**
     * Today's spending, and the way into the entry screen.
     *
     * Three figures and one button. The daily cap is here because a total on its
     * own says nothing — "620 ₺" is either fine or a disaster depending on what
     * was left — and the whole point of showing it in the bubble is to answer
     * that without opening anything.
     *
     * The button opens the app rather than an entry form in the overlay. That is
     * on purpose: a figure typed against a cap the user cannot see is the
     * spending this app exists to catch, and being sent into the app is also a
     * chance to see the screens either side of it.
     */
    fun spendPanel(
        context: Context,
        spentTodayLabel: String,
        capLabel: String,
        headroomLabel: String,
        overCap: Boolean,
        onOpenEntry: () -> Unit,
        onCancel: () -> Unit,
    ): View {
        val card = card(context).apply {
            addView(title(context, "Bugün harcanan"))
            addView(
                TextView(context).apply {
                    text = spentTodayLabel
                    setTextColor(Color.parseColor(if (overCap) DEFICIT else TEXT))
                    textSize = 34f
                    typeface = android.graphics.Typeface.MONOSPACE
                    setPadding(0, 12, 0, 4)
                },
            )
            addView(
                TextView(context).apply {
                    text = "Günlük sınır $capLabel"
                    setTextColor(Color.parseColor(if (overCap) DEFICIT else MUTED))
                    setPadding(0, 0, 0, 16)
                },
            )
            addView(
                TextView(context).apply {
                    text = "Harcanabilir $headroomLabel"
                    setTextColor(Color.parseColor(MUTED))
                    setPadding(0, 0, 0, 20)
                },
            )
            addView(
                primaryButton(context, "Para gir").apply {
                    setOnClickListener { onOpenEntry() }
                },
            )
            addView(ghostButton(context, "Kapat").apply { setOnClickListener { onCancel() } })
        }
        return scrim(context, card, onCancel, maxHeightRatio = 0.55f)
    }

    fun offplanPanel(
        context: Context,
        displacingTitle: String?,
        onSave: (Int, OffplanCategory) -> Unit,
        onCancel: () -> Unit,
    ): View {
        var minutes = 30
        var category = OffplanCategory.REST

        val durationRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val categoryRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val durationButtons = mutableListOf<TextView>()
        val categoryButtons = mutableListOf<TextView>()

        // Fifteen-minute chips, no free-text field: the totals have to stay
        // comparable across a week (C15).
        listOf(15, 30, 45, 60, 90).forEach { option ->
            val chip = chip(context, "$option dk", option == minutes)
            chip.setOnClickListener {
                minutes = option
                durationButtons.forEachIndexed { index, view ->
                    styleChip(view, listOf(15, 30, 45, 60, 90)[index] == minutes)
                }
            }
            durationButtons += chip
            durationRow.addView(chip)
        }
        OffplanCategory.entries.forEach { option ->
            val chip = chip(context, option.label, option == category)
            chip.setOnClickListener {
                category = option
                categoryButtons.forEachIndexed { index, view ->
                    styleChip(view, OffplanCategory.entries[index] == category)
                }
            }
            categoryButtons += chip
            categoryRow.addView(chip)
        }

        val card = card(context).apply {
            addView(title(context, "Plan dışı"))
            if (displacingTitle != null) {
                // Named before the save, never after (C15.2).
                addView(
                    TextView(context).apply {
                        text = "Vazgeçilen blok: $displacingTitle"
                        setTextColor(Color.parseColor("#D29922"))
                        setPadding(0, 8, 0, 8)
                    },
                )
            }
            addView(label(context, "Süre"))
            addView(durationRow, cardChildParams())
            addView(label(context, "Kategori"))
            addView(categoryRow, cardChildParams())
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END
                    addView(ghostButton(context, "Vazgeç").apply { setOnClickListener { onCancel() } })
                    addView(
                        primaryButton(context, "Kaydet").apply {
                            setOnClickListener { onSave(minutes, category) }
                        },
                    )
                },
                cardChildParams(),
            )
        }
        return scrim(context, card, onCancel)
    }

    // ------------------------------------------------------------- building

    private fun scrim(
        context: Context,
        card: View,
        onDismiss: () -> Unit,
        maxHeightRatio: Float = 0.6f,
    ): View = object : FrameLayout(context) {
        init {
            setBackgroundColor(Color.argb(170, 0, 0, 0))
            filterTouchesWhenObscured = true
            addView(
                card,
                LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM,
                ).apply { setMargins(32, 32, 32, 96) },
            )
            setOnTouchListener { _, event ->
                if ((event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED) != 0) {
                    true
                } else {
                    if (event.actionMasked == MotionEvent.ACTION_UP) onDismiss()
                    true
                }
            }
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            super.onMeasure(widthSpec, heightSpec)
            val maxHeight = (measuredHeight * maxHeightRatio).toInt()
            if (card.measuredHeight > maxHeight) {
                card.layoutParams.height = maxHeight
            }
        }
    }

    private fun card(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(36, 32, 36, 32)
        background = GradientDrawable().apply {
            cornerRadius = 36f
            setColor(Color.parseColor(SURFACE))
            setStroke(2, Color.parseColor("#2C3A4A"))
        }
        // Taps on the card itself must not fall through to the dismissing scrim.
        setOnClickListener { }
        isClickable = true
    }

    private fun cardChildParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { setMargins(0, 12, 0, 0) }

    private fun title(context: Context, text: String) = TextView(context).apply {
        this.text = text
        setTextColor(Color.parseColor(TEXT))
        textSize = 18f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun label(context: Context, text: String) = TextView(context).apply {
        this.text = text
        setTextColor(Color.parseColor(MUTED))
        textSize = 12f
        setPadding(0, 16, 0, 4)
    }

    private fun chip(context: Context, text: String, selected: Boolean) = TextView(context).apply {
        this.text = text
        setPadding(26, 14, 26, 14)
        styleChip(this, selected)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { setMargins(0, 0, 12, 0) }
    }

    private fun styleChip(view: TextView, selected: Boolean) {
        view.setTextColor(Color.parseColor(if (selected) PRIMARY else MUTED))
        view.background = GradientDrawable().apply {
            cornerRadius = 40f
            setColor(Color.parseColor(if (selected) SURFACE_HIGH else INK))
            setStroke(2, Color.parseColor(if (selected) PRIMARY else "#2C3A4A"))
        }
    }

    /**
     * A primary button that *looks* disabled when it is.
     *
     * A custom background drawable ignores the enabled state, so a disabled
     * button renders identically to an enabled one — the user taps the bright
     * blue Save on an empty note and nothing happens, with no explanation.
     */
    private fun primaryButton(context: Context, text: String) = object : Button(context) {
        override fun setEnabled(enabled: Boolean) {
            super.setEnabled(enabled)
            alpha = if (enabled) 1f else 0.4f
        }
    }.apply {
        this.text = text
        setTextColor(Color.parseColor("#08111C"))
        background = GradientDrawable().apply {
            cornerRadius = 40f
            setColor(Color.parseColor(PRIMARY))
        }
    }

    private fun ghostButton(context: Context, text: String) = Button(context).apply {
        this.text = text
        setTextColor(Color.parseColor(MUTED))
        background = null
    }
}
