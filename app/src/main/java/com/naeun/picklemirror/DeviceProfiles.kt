package com.naeun.picklemirror

/**
 * v0.2.2: 여러 공기계(기기) 프로필.
 *
 * 기기마다 이름·집(WiFi) 주소·외부(Tailscale) 주소·MCP 주소를 저장해 두고 한 번에 전환한다.
 */
data class DeviceProfile(
    val id: String,
    var name: String,
    var wsHome: String,
    var wsExt: String,
    var mcpUrl: String = ""
)

/**
 * 프로필 목록 직렬화 (순수 Kotlin — 단위 테스트 대상).
 * 한 줄에 기기 하나, 탭(\t) 구분, 값 안의 백슬래시·탭·줄바꿈은 이스케이프한다.
 */
object ProfileCodec {

    private const val FIELD_COUNT = 5

    fun encode(list: List<DeviceProfile>): String =
        list.joinToString("\n") { p ->
            listOf(p.id, p.name, p.wsHome, p.wsExt, p.mcpUrl)
                .joinToString("\t") { escape(it) }
        }

    fun decode(raw: String?): MutableList<DeviceProfile> {
        val out = mutableListOf<DeviceProfile>()
        if (raw.isNullOrEmpty()) return out
        val seen = mutableSetOf<String>()
        for (line in raw.split('\n')) {
            if (line.isEmpty()) continue
            val parts = line.split('\t').map { unescape(it) }
            if (parts.size < 4) continue
            val id = parts[0].trim()
            if (id.isEmpty() || !seen.add(id)) continue
            out += DeviceProfile(
                id = id,
                name = parts[1].trim().ifBlank { "서브폰" },
                wsHome = parts[2].trim(),
                wsExt = parts[3].trim(),
                mcpUrl = parts.getOrElse(4) { "" }.trim()
            )
        }
        return out
    }

    private fun escape(s: String): String = buildString {
        for (c in s) when (c) {
            '\\' -> append("\\\\")
            '\t' -> append("\\t")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            else -> append(c)
        }
    }

    private fun unescape(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> { append('\\'); i += 2; continue }
                    't' -> { append('\t'); i += 2; continue }
                    'n' -> { append('\n'); i += 2; continue }
                    'r' -> { append('\r'); i += 2; continue }
                }
            }
            append(c)
            i += 1
        }
    }
}

/** 프로필 목록 조작 (순수 Kotlin — 단위 테스트 대상). */
object DeviceProfiles {

    const val DEFAULT_ID = "sub1"
    const val MAX_PROFILES = 12
    const val DEFAULT_NAME = "서브폰"

    /** 활성 id 가 목록에 없으면 첫 번째 기기를 고른다. */
    fun pickActive(list: List<DeviceProfile>, activeId: String): DeviceProfile? =
        list.firstOrNull { it.id == activeId } ?: list.firstOrNull()

    fun upsert(list: MutableList<DeviceProfile>, profile: DeviceProfile) {
        val idx = list.indexOfFirst { it.id == profile.id }
        if (idx >= 0) list[idx] = profile else list.add(profile)
    }

    /** 마지막 1대는 지우지 않는다. 실제로 지웠으면 true. */
    fun remove(list: MutableList<DeviceProfile>, id: String): Boolean {
        if (list.size <= 1) return false
        return list.removeAll { it.id == id }
    }

    /** 새 기기 id: sub2, sub3 … 중 아직 없는 것 */
    fun newId(existing: List<DeviceProfile>): String {
        val used = existing.map { it.id }.toSet()
        var n = existing.size + 1
        while (used.contains("sub$n")) n += 1
        return "sub$n"
    }
}
