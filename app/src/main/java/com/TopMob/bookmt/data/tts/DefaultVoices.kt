package com.TopMob.bookmt.data.tts

import com.TopMob.bookmt.domain.model.ReaderSettings
import com.TopMob.bookmt.domain.model.SpeakerRole
import com.TopMob.bookmt.domain.model.VoiceAssignment
import com.TopMob.bookmt.domain.model.VoiceProfile
import java.util.concurrent.ConcurrentHashMap

object DefaultVoices {
    const val BUNDLED_MODEL_ID = "bundled-piper-ru"
    const val BUNDLED_ASSET_DIR = "tts/piper-ru"
    private val extraVoiceNames = ConcurrentHashMap<String, String>()

    val female = VoiceProfile(
        id = "piper-ru-irina",
        displayName = "Ирина (RU)",
        modelAssetPath = "$BUNDLED_ASSET_DIR/ru_RU-irina-medium.onnx",
        tokensAssetPath = "$BUNDLED_ASSET_DIR/irina-tokens.txt",
        sampleRate = 22050,
        speakerId = 0,
        suitableRoles = setOf(SpeakerRole.NARRATOR, SpeakerRole.FEMALE_CHARACTER),
    )

    val male = VoiceProfile(
        id = "piper-ru-ruslan",
        displayName = "Руслан (RU)",
        modelAssetPath = "$BUNDLED_ASSET_DIR/ru_RU-ruslan-medium.onnx",
        tokensAssetPath = "$BUNDLED_ASSET_DIR/ruslan-tokens.txt",
        sampleRate = 22050,
        speakerId = 0,
        suitableRoles = setOf(SpeakerRole.NARRATOR, SpeakerRole.MALE_CHARACTER),
    )

    val narrator = female
    val assignment = VoiceAssignment(narrator)

    fun forSettings(settings: ReaderSettings): VoiceAssignment =
        forVoices(listOf(female, male), settings)

    /** Builds a [VoiceAssignment] from any model's voice list (bundled or locally imported). */
    fun forVoices(voices: List<VoiceProfile>, settings: ReaderSettings): VoiceAssignment {
        val speed = settings.sanitized().ttsSpeed
        if (voices.isEmpty()) return VoiceAssignment(female.copy(speed = speed))

        val femaleCandidates = voices.filter { SpeakerRole.FEMALE_CHARACTER in it.suitableRoles }
        val maleCandidates = voices.filter { SpeakerRole.MALE_CHARACTER in it.suitableRoles }

        val primaryFemale = (femaleCandidates.firstOrNull() ?: voices.first()).copy(speed = speed)
        val primaryMale = (maleCandidates.firstOrNull() ?: voices.last()).copy(speed = speed)

        val narratorVoice = if (settings.ttsMaleVoice) primaryMale else primaryFemale
        if (!settings.ttsMultiVoice) return VoiceAssignment(narratorVoice)

        val dialogueFemale = (femaleCandidates.getOrNull(1) ?: primaryFemale).copy(speed = speed)
        val dialogueMale = (maleCandidates.getOrNull(1) ?: primaryMale).copy(speed = speed)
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
        return listOf(female, male).firstOrNull { it.id == id }?.displayName
            ?: extraVoiceNames[id]
            ?: id
    }
}
