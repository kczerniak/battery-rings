package cloud.kanvos.battwidget

/** Ładne nazwy urządzeń do widgetu. */
object Names {
    private val budsModel = Regex("""buds\s*(\d|\+)?(?:\s*(pro|fe|live|core))?""", RegexOption.IGNORE_CASE)

    /**
     * Nazwa modelu słuchawek Samsunga z nazwy Bluetooth, także po zmianie nazwy przez użytkownika:
     * "Galaxy Buds2 (A1B2)" → "Galaxy Buds2",
     * "Urządzenie Buds FE użytkownika Jan" → "Galaxy Buds FE".
     * Słuchawki innych marek (isGalaxy = false) dostają tylko ucięty sufiks "(…)".
     */
    fun buds(btName: String?, isGalaxy: Boolean): String {
        val name = btName?.trim().orEmpty()
        if (!isGalaxy && !name.contains("Galaxy", ignoreCase = true)) {
            return stripSuffix(name).ifEmpty { "Słuchawki" }
        }
        val m = budsModel.find(name) ?: return "Galaxy Buds"
        val gen = m.groupValues[1]
        val variant = when (m.groupValues[2].lowercase()) {
            "pro" -> " Pro"
            "fe" -> " FE"
            "live" -> " Live"
            "core" -> " Core"
            else -> ""
        }
        return "Galaxy Buds$gen$variant"
    }

    /** "Galaxy Watch7 (07FW)" → "Galaxy Watch7" */
    fun stripSuffix(name: String) = name.substringBefore(" (").trim()
}
