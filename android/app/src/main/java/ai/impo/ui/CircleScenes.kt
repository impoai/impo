package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.GroupPicture
import ai.impo.client.GroupTemplate
import ai.impo.client.GroupTemplateSection
import ai.impo.client.SwitchPicture
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

private class OwnScene(@DrawableRes val art: Int, @StringRes val name: Int, @StringRes val detail: Int, @StringRes val help: Int, val openers: List<Int>,
    @StringRes val role: Int? = null)

@Serializable(with = CircleSceneSerializer::class)
internal class CircleScene private constructor(val id: String, val picture: GroupPicture?, private val own: OwnScene?, val template: GroupTemplate? = null) {
    @get:DrawableRes val art: Int? get() = own?.art
    val title: String get() = own?.let { appString(it.name) } ?: template?.name.orEmpty()
    val detail: String get() = own?.let { appString(it.detail) } ?: template?.description.orEmpty()
    val help: String get() = own?.let { appString(it.help) } ?: template?.help?.ifBlank { null } ?: detail
    val openers: List<String> get() = own?.openers?.map { appString(it) } ?: template?.openers?.ifEmpty { null } ?: Blank.openers
    val role: String? get() = own?.role?.let { appString(it) }

    override fun equals(other: Any?) = other is CircleScene && other.id == id
    override fun hashCode() = id.hashCode()

    class Section(val id: String, val title: String, val scenes: List<CircleScene>) {
        companion object {
            val entries: List<Section> get() = listOf(
                Section("home", appString(R.string.circle_scene_section_home), listOf(Household, Couple, BabyLog, ElderCare)),
                Section("friends", appString(R.string.circle_scene_section_friends), listOf(Trip, GetTogether, GameNight, MurderMystery, Workout, BookClub)),
                Section("projects", appString(R.string.circle_scene_section_projects), listOf(Renovation, StudyGroup, TeamWeekly, CoWrite)),
            )

            fun all(templates: List<GroupTemplate>): List<Section> {
                val own = entries
                val scenes = templates.mapNotNull { template -> of(template)?.let { it to template.section } }
                val grouped = scenes.any { it.second != null }
                val more = GroupTemplateSection("more", appString(R.string.nav_shell_more))
                val titles = linkedMapOf<String, String>()
                val sections = linkedMapOf<String, MutableList<CircleScene>>()
                fun add(scene: CircleScene, id: String, title: String) {
                    titles.getOrPut(id) { title }
                    sections.getOrPut(id) { mutableListOf() } += scene
                }
                if (grouped) scenes.forEach { (scene, listed) ->
                    val section = listed ?: own.firstOrNull { scene in it.scenes }?.let { GroupTemplateSection(it.id, it.title) } ?: more
                    add(scene, section.id, section.name)
                }
                val placed = sections.values.flatten().toSet()
                own.forEach { section -> section.scenes.filter { it !in placed }.forEach { add(it, section.id, section.title) } }
                if (!grouped) scenes.filter { it.first.template != null }.forEach { add(it.first, more.id, more.name) }
                return sections.map { (id, listed) -> Section(id, titles.getValue(id), listed) }
            }
        }
    }

    companion object {
        val Blank = CircleScene("blank", null, OwnScene(R.drawable.circle_scene_blank, R.string.circle_scene_blank_name, R.string.circle_scene_blank_detail, R.string.circle_scene_blank_help,
            listOf(R.string.circle_scene_blank_opener1, R.string.circle_scene_blank_opener2, R.string.circle_scene_blank_opener3), R.string.circle_scene_blank_role))
        val Household = CircleScene("household", GroupPicture("noto/1f3e0", "orange"), OwnScene(R.drawable.circle_scene_household, R.string.circle_scene_household_name, R.string.circle_scene_household_detail, R.string.circle_scene_household_help,
            listOf(R.string.circle_scene_household_opener1, R.string.circle_scene_household_opener2, R.string.circle_scene_household_opener3)))
        val Couple = CircleScene("couple", GroupPicture("noto/1f495", "purple"), OwnScene(R.drawable.circle_scene_couple, R.string.circle_scene_couple_name, R.string.circle_scene_couple_detail, R.string.circle_scene_couple_help,
            listOf(R.string.circle_scene_couple_opener1, R.string.circle_scene_couple_opener2, R.string.circle_scene_couple_opener3), R.string.circle_scene_couple_role))
        val BabyLog = CircleScene("baby-log", GroupPicture("noto/1f423", "pink"), OwnScene(R.drawable.circle_scene_baby_log, R.string.circle_scene_baby_log_name, R.string.circle_scene_baby_log_detail, R.string.circle_scene_baby_log_help,
            listOf(R.string.circle_scene_baby_log_opener1, R.string.circle_scene_baby_log_opener2, R.string.circle_scene_baby_log_opener3)))
        val ElderCare = CircleScene("elder-care", GroupPicture("noto/1fac2", "forest"), OwnScene(R.drawable.circle_scene_elder_care, R.string.circle_scene_elder_care_name, R.string.circle_scene_elder_care_detail, R.string.circle_scene_elder_care_help,
            listOf(R.string.circle_scene_elder_care_opener1, R.string.circle_scene_elder_care_opener2, R.string.circle_scene_elder_care_opener3), R.string.circle_scene_elder_care_role))
        val Trip = CircleScene("trip", GroupPicture("noto/2708_fe0f", "blue"), OwnScene(R.drawable.circle_scene_trip, R.string.circle_scene_trip_name, R.string.circle_scene_trip_detail, R.string.circle_scene_trip_help,
            listOf(R.string.circle_scene_trip_opener1, R.string.circle_scene_trip_opener2, R.string.circle_scene_trip_opener3)))
        val GetTogether = CircleScene("get-together", GroupPicture("noto/1f389", "purple"), OwnScene(R.drawable.circle_scene_get_together, R.string.circle_scene_get_together_name, R.string.circle_scene_get_together_detail, R.string.circle_scene_get_together_help,
            listOf(R.string.circle_scene_get_together_opener1, R.string.circle_scene_get_together_opener2, R.string.circle_scene_get_together_opener3)))
        val GameNight = CircleScene("game-night", GroupPicture("noto/1f3b2", "pink"), OwnScene(R.drawable.circle_scene_game_night, R.string.circle_scene_game_night_name, R.string.circle_scene_game_night_detail, R.string.circle_scene_game_night_help,
            listOf(R.string.circle_scene_game_night_opener1, R.string.circle_scene_game_night_opener2, R.string.circle_scene_game_night_opener3), R.string.circle_scene_game_night_role))
        val MurderMystery = CircleScene("murder-mystery", GroupPicture("noto/1f50e", "gray"), OwnScene(R.drawable.circle_scene_murder_mystery, R.string.circle_scene_murder_mystery_name, R.string.circle_scene_murder_mystery_detail, R.string.circle_scene_murder_mystery_help,
            listOf(R.string.circle_scene_murder_mystery_opener1, R.string.circle_scene_murder_mystery_opener2, R.string.circle_scene_murder_mystery_opener3)))
        val Workout = CircleScene("workout", GroupPicture("noto/1f4aa", "forest"), OwnScene(R.drawable.circle_scene_workout, R.string.circle_scene_workout_name, R.string.circle_scene_workout_detail, R.string.circle_scene_workout_help,
            listOf(R.string.circle_scene_workout_opener1, R.string.circle_scene_workout_opener2, R.string.circle_scene_workout_opener3)))
        val BookClub = CircleScene("book-club", GroupPicture("noto/1f4da", "teal"), OwnScene(R.drawable.circle_scene_book_club, R.string.circle_scene_book_club_name, R.string.circle_scene_book_club_detail, R.string.circle_scene_book_club_help,
            listOf(R.string.circle_scene_book_club_opener1, R.string.circle_scene_book_club_opener2, R.string.circle_scene_book_club_opener3)))
        val Renovation = CircleScene("renovation", GroupPicture("noto/1f6e0_fe0f", "orange"), OwnScene(R.drawable.circle_scene_renovation, R.string.circle_scene_renovation_name, R.string.circle_scene_renovation_detail, R.string.circle_scene_renovation_help,
            listOf(R.string.circle_scene_renovation_opener1, R.string.circle_scene_renovation_opener2, R.string.circle_scene_renovation_opener3)))
        val StudyGroup = CircleScene("study-group", GroupPicture("noto/1f393", "yellow"), OwnScene(R.drawable.circle_scene_study_group, R.string.circle_scene_study_group_name, R.string.circle_scene_study_group_detail, R.string.circle_scene_study_group_help,
            listOf(R.string.circle_scene_study_group_opener1, R.string.circle_scene_study_group_opener2, R.string.circle_scene_study_group_opener3)))
        val TeamWeekly = CircleScene("team-weekly", GroupPicture("noto/1f680", "blue"), OwnScene(R.drawable.circle_scene_team_weekly, R.string.circle_scene_team_weekly_name, R.string.circle_scene_team_weekly_detail, R.string.circle_scene_team_weekly_help,
            listOf(R.string.circle_scene_team_weekly_opener1, R.string.circle_scene_team_weekly_opener2, R.string.circle_scene_team_weekly_opener3)))
        val CoWrite = CircleScene("co-write", GroupPicture("noto/270d_fe0f", "teal"), OwnScene(R.drawable.circle_scene_co_write, R.string.circle_scene_co_write_name, R.string.circle_scene_co_write_detail, R.string.circle_scene_co_write_help,
            listOf(R.string.circle_scene_co_write_opener1, R.string.circle_scene_co_write_opener2, R.string.circle_scene_co_write_opener3)))
        val entries = listOf(Blank, Household, Couple, BabyLog, ElderCare, Trip, GetTogether, GameNight, MurderMystery, Workout, BookClub, Renovation, StudyGroup, TeamWeekly, CoWrite)

        fun of(template: GroupTemplate): CircleScene? {
            val own = entries.firstOrNull { it.id == template.id }
            return if (own != null) own.takeIf { it != Blank } else template.picture?.let { CircleScene(template.id, it, null, template) }
        }
        fun of(picture: GroupPicture, templates: List<GroupTemplate> = emptyList()): CircleScene? =
            entries.firstOrNull { it.picture == picture } ?: templates.firstOrNull { it.picture == picture }?.let(::of)
        fun of(look: SwitchPicture, templates: List<GroupTemplate>): CircleScene = (look as? SwitchPicture.Sticker)?.let { of(it.picture, templates) } ?: Blank
        fun isRole(personality: String): Boolean = personality.isNotEmpty() && entries.any { it.role == personality }
    }
}

@Serializable private class SavedCircleScene(val id: String, val template: GroupTemplate? = null)

internal object CircleSceneSerializer : KSerializer<CircleScene> {
    private val saved = SavedCircleScene.serializer()
    override val descriptor: SerialDescriptor = saved.descriptor
    override fun serialize(encoder: Encoder, value: CircleScene) = encoder.encodeSerializableValue(saved, SavedCircleScene(value.id, value.template))
    override fun deserialize(decoder: Decoder): CircleScene = decoder.decodeSerializableValue(saved).let { scene ->
        scene.template?.let(CircleScene::of) ?: CircleScene.entries.firstOrNull { it.id == scene.id } ?: CircleScene.Blank
    }
}

private val sceneTones = mapOf(
    "orange" to (0xFFFFEEDA to 0xFFFAD0A4), "blue" to (0xFFE2EFFC to 0xFFB7D4F4), "purple" to (0xFFECE7FC to 0xFFCFC3F2), "pink" to (0xFFFDE8EF to 0xFFF3C1D4),
    "yellow" to (0xFFFEF4D5 to 0xFFF5DC95), "teal" to (0xFFDCF3EF to 0xFFA9DCD5), "gray" to (0xFFEEF1EE to 0xFFCCD5CF), "forest" to (0xFFE3F2E5 to 0xFFBFE0C8),
)

@Composable internal fun CircleSceneTile(scene: CircleScene, size: Dp, modifier: Modifier = Modifier) {
    val art = scene.art
    if (art == null) {
        scene.picture?.let { Box(modifier) { GroupStickerPicture(it, size) } }
        return
    }
    val colors = LocalImpoColors.current
    val dark = colors.paper.luminance() < .5f
    val shape = RoundedCornerShape(size * .26f)
    val (top, bottom) = sceneTones[scene.picture?.background] ?: sceneTones.getValue("forest")
    Box(modifier.size(size).clip(shape).drawWithContent {
        drawContent()
        if (dark) drawRect(Color.Black.copy(alpha = .1f))
    }.background(Brush.verticalGradient(listOf(Color(top), Color(bottom))))
        .border(1.dp, Brush.verticalGradient(0f to Color.White.copy(alpha = .55f), .5f to Color.Transparent), shape)
        .border(.6.dp, colors.border, shape).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Image(painterResource(art), null, Modifier.size(size * .84f))
    }
}
