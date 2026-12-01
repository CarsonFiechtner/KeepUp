package io.github.carsonfiechtner.keepup.data.export

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.carsonfiechtner.keepup.BuildConfig
import io.github.carsonfiechtner.keepup.data.db.AppGroupDao
import io.github.carsonfiechtner.keepup.data.db.EntryDao
import io.github.carsonfiechtner.keepup.data.db.HabitDao
import io.github.carsonfiechtner.keepup.data.db.UnitDao
import io.github.carsonfiechtner.keepup.data.db.UsageDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/** Versioned, lossless export of all user data (design doc §13). Dates are ISO-8601 strings. */
@Serializable
data class ExportFile(
    val schemaVersion: Int = SCHEMA_VERSION,
    val app: String = "KeepUp",
    val appVersion: String,
    val exportedAt: String,
    val units: List<UnitDto>,
    val habits: List<HabitDto>,
    val goals: List<GoalDto>,
    val entries: List<EntryDto>,
    /** Added in schema 2. */
    val appGroups: List<AppGroupDto> = emptyList(),
    /** Saved per-app foreground time (schema 2). */
    val usageDaily: List<UsageDailyDto> = emptyList(),
) {
    companion object {
        const val SCHEMA_VERSION = 3
    }
}

@Serializable
data class AppGroupDto(val id: Long, val name: String, val packages: List<String>)

@Serializable
data class UsageDailyDto(val date: String, val packageName: String, val foregroundMs: Long)

@Serializable
data class UnitDto(
    val id: Long,
    val name: String,
    val label: String,
    val kind: String,
    val decimals: Int,
    val quickAdd: Double,
    val isBuiltin: Boolean,
)

@Serializable
data class HabitDto(
    val id: Long,
    val name: String,
    val description: String?,
    val icon: String,
    val color: Long,
    val period: String,
    val anchorDate: String,
    val unitId: Long,
    val sourceType: String,
    val sourceConfig: String?,
    val sortOrder: Int,
    val createdAt: String,
    val archivedAt: String?,
)

@Serializable
data class GoalDto(
    val habitId: Long,
    val effectiveFrom: String,
    val direction: String,
    val target: Double,
    /** Earn-it ramp (format v3); absent in older backups. */
    val rampStep: Double? = null,
    val rampEvery: Int? = null,
    val rampCap: Double? = null,
)

@Serializable
data class EntryDto(
    val id: Long,
    val habitId: Long,
    val date: String,
    val loggedAt: String,
    val value: Double,
    val note: String?,
    val origin: String,
    val externalKey: String?,
)

@Singleton
class ExportService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val unitDao: UnitDao,
    private val habitDao: HabitDao,
    private val entryDao: EntryDao,
    private val appGroupDao: AppGroupDao,
    private val usageDao: UsageDao,
    private val clock: Clock,
) {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    suspend fun buildExport(): ExportFile = ExportFile(
        appVersion = BuildConfig.VERSION_NAME,
        exportedAt = clock.instant().toString(),
        units = unitDao.getAll().map {
            UnitDto(it.id, it.name, it.label, it.kind.name, it.decimals, it.quickAdd, it.isBuiltin)
        },
        habits = habitDao.getAll().map { row ->
            val h = row.habit
            HabitDto(
                h.id, h.name, h.description, h.icon, h.color, h.period.name, h.anchorDate.toString(), h.unitId,
                h.sourceType, h.sourceConfig, h.sortOrder, h.createdAt.toString(), h.archivedAt?.toString(),
            )
        },
        goals = habitDao.getAllGoals().map {
            GoalDto(it.habitId, it.effectiveFrom.toString(), it.direction.name, it.target, it.rampStep, it.rampEvery, it.rampCap)
        },
        entries = entryDao.getAll().map {
            EntryDto(
                it.id, it.habitId, it.date.toString(), it.loggedAt.toString(), it.value, it.note,
                it.origin.name, it.externalKey,
            )
        },
        appGroups = appGroupDao.getAll().map { g ->
            AppGroupDto(g.group.id, g.group.name, g.members.map { it.packageName }.sorted())
        },
        usageDaily = usageDao.all().map { UsageDailyDto(it.date.toString(), it.packageName, it.foregroundMs) },
    )

    fun encode(file: ExportFile): String = json.encodeToString(ExportFile.serializer(), file)

    /** Writes the JSON export to a document the user picked with the system file picker. */
    suspend fun writeTo(uri: Uri) = writeText(uri, encode(buildExport()))

    /** Writes all entries as CSV. */
    suspend fun writeCsvTo(uri: Uri) = writeText(uri, CsvExport.build(buildExport()))

    private suspend fun writeText(uri: Uri, text: String) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) }
            ?: error("Couldn't open the file for writing")
    }
}
