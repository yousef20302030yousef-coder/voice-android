package com.yousef.voiceassistant.data

enum class Emotion(val id: String) {
    CALM("calm"),
    HAPPY("happy"),
    EXCITED("excited"),
    SAD("sad"),
    THINKING("thinking");

    companion object {
        fun from(raw: String?): Emotion {
            return when (raw?.trim()?.lowercase()) {
                "happy", "joy", "fun", "مبسوط" -> HAPPY
                "excited", "متحمس" -> EXCITED
                "sad", "زعلان" -> SAD
                "thinking", "مفكر" -> THINKING
                else -> CALM
            }
        }

        /** Guesses a mood from the reply text when the model does not send one. */
        fun guess(text: String): Emotion {
            val t = text.lowercase()
            val sad = listOf("معلش", "للأسف", "مشكلة", "آسف", "اسف", "مش قادر", "error", "sorry")
            val happy = listOf("تمام", "رائع", "مبروك", "جميل", "أهلا", "اهلا", "حلو", "great", "happy")
            val excited = listOf("يلا", "بسرعة", "جديد", "متحمس", "wow", "!" )
            return when {
                sad.any { t.contains(it) } -> SAD
                excited.any { t.contains(it) } -> EXCITED
                happy.any { t.contains(it) } -> HAPPY
                else -> CALM
            }
        }
    }
}
