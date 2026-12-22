package pro.branta.enums

enum class BrantaEnvironment(val url: String) {
    Staging("https://api.staging.branta.pro"),
    Production("https://api.branta.pro"),
    Localhost("http://localhost:3000");

    /** `Production`, `Staging`, `Localhost`: the names every Branta SDK uses in messages. */
    internal val label: String
        get() = when (this) {
            Production -> "Production"
            Staging -> "Staging"
            Localhost -> "Localhost"
        }
}
