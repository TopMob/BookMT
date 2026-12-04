package com.TopMob.bookmt.data.tts

import com.TopMob.bookmt.domain.model.ReaderSettings
import com.TopMob.bookmt.domain.model.SpeakerRole
import com.TopMob.bookmt.domain.model.VoiceAssignment
import com.TopMob.bookmt.domain.model.VoiceProfile
import java.util.concurrent.ConcurrentHashMap

object DefaultVoices {
    const val BUNDLED_MODEL_ID = "bundled-teratts-v2"
    const val BUNDLED_ASSET_DIR = "tts/teratts"
    private val extraVoiceNames = ConcurrentHashMap<String, String>()

    val female = VoiceProfile(
        id = "teratts-ru-f1",
        displayName = "Алиса (RU)",
        modelAssetPath = "ru_f1",
        tokensAssetPath = "",
        sampleRate = BundledTeraTtsBackend.SAMPLE_RATE,
        speakerId = 0,
        suitableRoles = setOf(SpeakerRole.NARRATOR, SpeakerRole.FEMALE_CHARACTER),
    )

    val femaleDialogue = VoiceProfile(
        id = "teratts-ru-f2",
        displayName = "Елена (RU)",
        modelAssetPath = "ru_f2",
        tokensAssetPath = "",
        sampleRate = BundledTeraTtsBackend.SAMPLE_RATE,
        speakerId = 1,
        suitableRoles = setOf(SpeakerRole.NARRATOR, SpeakerRole.FEMALE_CHARACTER),
    )

    val male = VoiceProfile(
        id = "teratts-ru-m1",
        displayName = "Дмитрий (RU)",
        modelAssetPath = "ru_m1",
        tokensAssetPath = "",
        sampleRate = BundledTeraTtsBackend.SAMPLE_RATE,
        speakerId = 2,
        suitableRoles = setOf(SpeakerRole.NARRATOR, SpeakerRole.MALE_CHARACTER),
    )

    val maleDialogue = VoiceProfile(
        id = "teratts-ru-m5",
        displayName = "Максим (RU)",
        modelAssetPath = "ru_m5",
        tokensAssetPath = "",
        sampleRate = BundledTeraTtsBackend.SAMPLE_RATE,
        speakerId = 3,
        suitableRoles = setOf(SpeakerRole.NARRATOR, SpeakerRole.MALE_CHARACTER),
    )

    val allBundled = listOf(female, femaleDialogue, male, maleDialogue)

    val narrator = female
    val assignment = VoiceAssignment(narrator)

    fun forSettings(settings: ReaderSettings): VoiceAssignment =
        forVoices(allBundled, settings)

    /** Builds a [VoiceAssignment] from any model's voice list (bundled or locally imported). */
    fun forVoices(voices: List<VoiceProfile>, settings: ReaderSettings): VoiceAssignment {
        val speed = settings.sanitized().ttsSpeed
        if (voices.isEmpty()) return VoiceAssignment(female.copy(speed = speed))

        val femaleCandidates = voices.filter { SpeakerRole.FEMALE_CHARACTER in it.suitableRoles }
        val maleCandidates = voices.filter { SpeakerRole.MALE_CHARACTER in it.suitableRoles }

        val primaryFemale = (femaleCandidates.firstOrNull() ?: voices.first()).copy(speed = speed)
        val primaryMale = (maleCandidates.firstOrNull() ?: voices.last()).copy(speed = speed)

        val narratorVoice = (
            voices.firstOrNull { it.id == settings.ttsNarratorVoiceId }
                ?: if (settings.ttsMaleVoice) primaryMale else primaryFemale
            ).copy(speed = speed)
        if (!settings.ttsMultiVoice) return VoiceAssignment(narratorVoice)

        val dialogueFemale = (
            voices.firstOrNull { it.id == settings.ttsFemaleVoiceId }
                ?: femaleCandidates.firstOrNull { it.id != narratorVoice.id }
                ?: primaryFemale
            ).copy(speed = speed)
        val dialogueMale = (
            voices.firstOrNull { it.id == settings.ttsMaleVoiceId }
                ?: maleCandidates.firstOrNull { it.id != narratorVoice.id }
                ?: primaryMale
            ).copy(speed = speed)
        return VoiceAssignment(
            narrator = narratorVoice,
            maleCharacter = dialogueMale,
            femaleCharacter = dialogueFemale,
            unknownCharacter = null,
        )
    }

    fun registerVoices(voices: List<VoiceProfile>) {
        voices.forEach { extraVoiceNames[it.id] = it.displayName }
    }

    fun name(id: String, context: android.content.Context? = null): String {
        if (context != null) {
            if (id == female.id) return context.getString(com.TopMob.bookmt.R.string.voice_female)
            if (id == male.id) return context.getString(com.TopMob.bookmt.R.string.voice_male)
        }
        return allBundled.firstOrNull { it.id == id }?.displayName
            ?: extraVoiceNames[id]
            ?: id
    }
}
