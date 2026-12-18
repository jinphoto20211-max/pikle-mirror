package com.naeun.picklemirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * v0.2.2 레이아웃 회귀 테스트.
 *  - 메인 화면 상단에 권한 체크리스트 카드(4항목 + 버튼 4개)가 탭보다 먼저 있다.
 *  - 뷰어 패널에 다중 기기 프로필 칩 컨테이너와 추가/삭제 버튼이 있다.
 *  - 미니창에 최소화(−) 버튼과 작은 알약(minPill)이 있고, 알약은 처음엔 숨겨져 있다.
 */
class V022LayoutTest {

    private fun layoutFile(name: String): File {
        val candidates = listOf(
            "src/main/res/layout/$name",
            "app/src/main/res/layout/$name",
            "../app/src/main/res/layout/$name"
        )
        for (path in candidates) {
            val f = File(path)
            if (f.isFile) return f
        }
        fail("$name 을 찾지 못했습니다. 작업 디렉터리: " + File(".").absolutePath)
        throw AssertionError("unreachable")
    }

    private fun parse(name: String): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        return factory.newDocumentBuilder().parse(layoutFile(name))
    }

    /** 문서 순서대로 모든 요소의 android:id ("@+id/xxx" → "xxx") */
    private fun idsInOrder(doc: org.w3c.dom.Document): List<String> {
        val out = mutableListOf<String>()
        val all = doc.getElementsByTagName("*")
        for (i in 0 until all.length) {
            val el = all.item(i) as Element
            val id = el.getAttribute("android:id")
            if (id.startsWith("@+id/")) out += id.removePrefix("@+id/")
            else if (id.startsWith("@id/")) out += id.removePrefix("@id/")
        }
        return out
    }

    private fun findById(doc: org.w3c.dom.Document, id: String): Element? {
        val all = doc.getElementsByTagName("*")
        for (i in 0 until all.length) {
            val el = all.item(i) as Element
            if (el.getAttribute("android:id") == "@+id/$id" || el.getAttribute("android:id") == "@id/$id") return el
        }
        return null
    }

    @Test
    fun checklistCardIsAtTopBeforeTabs() {
        val doc = parse("activity_main.xml")
        val ids = idsInOrder(doc)
        assertTrue("checklistCard 가 있어야 한다", ids.contains("checklistCard"))
        assertTrue("tabViewer 가 있어야 한다", ids.contains("tabViewer"))
        assertTrue(
            "권한 체크리스트 카드는 탭보다 위(상단)에 있어야 한다",
            ids.indexOf("checklistCard") < ids.indexOf("tabViewer")
        )
    }

    @Test
    fun checklistHasFourRowsWithFixButtons() {
        val doc = parse("activity_main.xml")
        val ids = idsInOrder(doc).toSet()
        for (id in listOf(
            "textChecklistSummary",
            "textCheckAccessibility", "btnFixAccessibility",
            "textCheckOverlay", "btnFixOverlay",
            "textCheckBattery", "btnFixBattery",
            "textCheckProjection", "btnFixProjection"
        )) {
            assertTrue("체크리스트 요소 @id/$id 가 없습니다", ids.contains(id))
        }
        val card = findById(doc, "checklistCard")
        assertNotNull(card)
        // 카드가 탭·패널 바깥(형제)이라 어느 탭에서도 보인다
        assertEquals("LinearLayout", card!!.tagName)
    }

    @Test
    fun viewerPanelHasDeviceProfileControls() {
        val doc = parse("activity_main.xml")
        val ids = idsInOrder(doc).toSet()
        for (id in listOf("profileChips", "btnAddProfile", "btnDeleteProfile", "inputDeviceName")) {
            assertTrue("기기 프로필 요소 @id/$id 가 없습니다", ids.contains(id))
        }
        val chips = findById(doc, "profileChips")
        assertNotNull(chips)
        assertEquals("LinearLayout", chips!!.tagName)
        val add = findById(doc, "btnAddProfile")
        val del = findById(doc, "btnDeleteProfile")
        assertTrue("추가 버튼은 클릭 가능해야 한다", add?.getAttribute("android:clickable") == "true")
        assertTrue("삭제 버튼은 클릭 가능해야 한다", del?.getAttribute("android:clickable") == "true")
    }

    @Test
    fun overlayHasMinimizeButtonAndHiddenPill() {
        val doc = parse("overlay_card.xml")
        val btnMin = findById(doc, "btnMin")
        val pill = findById(doc, "minPill")
        val label = findById(doc, "minPillLabel")
        assertNotNull("@id/btnMin 이 없습니다", btnMin)
        assertNotNull("@id/minPill 이 없습니다", pill)
        assertNotNull("@id/minPillLabel 이 없습니다", label)

        assertEquals("TextView", btnMin!!.tagName)
        assertEquals("true", btnMin.getAttribute("android:clickable"))
        // 알약은 DraggableTitleBar(끌어서 이동 가능) 이고 처음에는 숨김
        assertEquals("com.naeun.picklemirror.viewer.DraggableTitleBar", pill!!.tagName)
        assertEquals("gone", pill.getAttribute("android:visibility"))
        // 알약 라벨이 탭을 받아 창을 복원한다
        assertEquals("true", label!!.getAttribute("android:clickable"))
    }

    @Test
    fun minimizeButtonStaysWithinTitleBar() {
        val doc = parse("overlay_card.xml")
        val titleBar = findById(doc, "titleBar")
        assertNotNull(titleBar)
        var child = findById(doc, "btnMin")?.parentNode
        var found = false
        while (child != null) {
            val el = child as? Element
            if (el != null && el.getAttribute("android:id") == "@+id/titleBar") {
                found = true
                break
            }
            child = child.parentNode
        }
        assertTrue("btnMin 은 타이틀 바 안에 있어야 한다", found)
    }
}
