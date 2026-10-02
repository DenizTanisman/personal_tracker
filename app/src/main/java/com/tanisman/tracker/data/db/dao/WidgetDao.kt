package com.tanisman.tracker.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.tanisman.tracker.data.db.entity.WidgetCategoryEntity
import com.tanisman.tracker.data.db.entity.WidgetLayoutEntity
import com.tanisman.tracker.data.db.entity.WidgetSectionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface WidgetDao {

    @Upsert suspend fun upsertLayout(layout: WidgetLayoutEntity)

    @Query("SELECT * FROM widget_layouts ORDER BY `order` ASC, id ASC")
    fun layouts(): Flow<List<WidgetLayoutEntity>>

    @Query("SELECT * FROM widget_layouts ORDER BY `order` ASC, id ASC")
    suspend fun layoutsOnce(): List<WidgetLayoutEntity>

    @Query("SELECT * FROM widget_layouts WHERE id = :id")
    suspend fun layout(id: String): WidgetLayoutEntity?

    /** The layout placed at a given slot on the launcher grid, if any. */
    @Query("SELECT * FROM widget_layouts WHERE app_widget_id = :appWidgetId")
    suspend fun layoutForWidget(appWidgetId: Int): WidgetLayoutEntity?

    @Query("DELETE FROM widget_layouts WHERE id = :id")
    suspend fun deleteLayout(id: String)

    @Upsert suspend fun upsertSections(sections: List<WidgetSectionEntity>)

    @Query("SELECT * FROM widget_sections WHERE layout_id = :layoutId ORDER BY `order` ASC")
    suspend fun sectionsOf(layoutId: String): List<WidgetSectionEntity>

    @Query("SELECT * FROM widget_sections ORDER BY layout_id ASC, `order` ASC")
    fun allSections(): Flow<List<WidgetSectionEntity>>

    @Query("DELETE FROM widget_sections WHERE layout_id = :layoutId")
    suspend fun clearSections(layoutId: String)

    @Upsert suspend fun upsertCategory(category: WidgetCategoryEntity)

    @Query("SELECT * FROM widget_categories ORDER BY `order` ASC, id ASC")
    fun categories(): Flow<List<WidgetCategoryEntity>>

    @Query("SELECT * FROM widget_categories ORDER BY `order` ASC, id ASC")
    suspend fun categoriesOnce(): List<WidgetCategoryEntity>

    @Query("DELETE FROM widget_categories WHERE id = :id")
    suspend fun deleteCategory(id: String)

    @Query("DELETE FROM widget_layouts") suspend fun clearLayouts()
    @Query("DELETE FROM widget_categories") suspend fun clearCategories()
}
