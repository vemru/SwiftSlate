package com.musheer360.swiftslate.model

object ProviderType {
    const val GEMINI = "gemini"
    const val GROQ = "groq"
    const val CUSTOM = "custom"
    const val ONDEVICE = "ondevice"

    private val VALID = setOf(GEMINI, GROQ, CUSTOM, ONDEVICE)
    fun sanitize(value: String?): String = if (value in VALID) value!! else GEMINI
}
