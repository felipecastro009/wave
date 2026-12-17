package com.wave.music

import java.util.Locale

// All ~100 YouTube Music supported country/region codes (ISO 3166-1 alpha-2).
internal val YTM_REGIONS = listOf(
    "AE", "AR", "AT", "AU", "AZ", "BA", "BD", "BE", "BG", "BH",
    "BO", "BR", "BY", "CA", "CH", "CL", "CO", "CR", "CY", "CZ",
    "DE", "DK", "DO", "DZ", "EC", "EE", "EG", "ES", "FI", "FR",
    "GB", "GE", "GH", "GR", "GT", "HK", "HN", "HR", "HU", "ID",
    "IE", "IL", "IN", "IQ", "IS", "IT", "JM", "JO", "JP", "KE",
    "KH", "KR", "KW", "KZ", "LA", "LB", "LI", "LK", "LT", "LU",
    "LV", "LY", "MA", "ME", "MK", "MT", "MX", "MY", "NG", "NI",
    "NL", "NO", "NP", "NZ", "OM", "PA", "PE", "PG", "PH", "PK",
    "PL", "PR", "PT", "PY", "QA", "RO", "RS", "RU", "SA", "SE",
    "SG", "SI", "SK", "SN", "SV", "TH", "TN", "TR", "TW", "TZ",
    "UA", "UG", "US", "UY", "VE", "VN", "YE", "ZA", "ZW"
)

/** Pure region resolution for the `gl` parameter of YouTube Music calls. */
internal object YtRegion {
    const val FALLBACK = "BR"
    private val supported = YTM_REGIONS.toSet()

    private fun supportedOrNull(code: String?): String? =
        code?.trim()?.uppercase(Locale.ROOT)?.takeIf { it in supported }

    /** Catalog region when supported, else the system country when supported, else [FALLBACK]. A blank catalog region means Worldwide. */
    fun resolveGl(catalogRegion: String?, systemCountry: String?): String =
        supportedOrNull(catalogRegion) ?: supportedOrNull(systemCountry) ?: FALLBACK

    /** Region pre-selected in the welcome flow: the system country when supported, else [FALLBACK]. */
    fun suggestedMarket(systemCountry: String?): String = supportedOrNull(systemCountry) ?: FALLBACK
}
