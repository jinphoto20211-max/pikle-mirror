package com.naeun.picklemirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * v0.2.3 레이아웃 회귀 테스트.
 *  - 첫 화면: 권한 카드 → 빠른 상태/원터치 켜기·끄기 카드 → 탭 순서로 스크롤 없이 들어온다.
 *  - 권한 카드: 클릭 가능한 헤더(checklistHeader)와 접히는 본문(checklistBody)이 나뉘어 있다.
 *  - 뷰어/송신 패널: 빨간(bg_danger) '■ 미니창 끄기' · '■ 송신 중지' 버튼이 있다.
 *  - 고급 설정(주소 입력·스트리밍 모드 등)과 사용법은 기본 접힘(gone) 이다.
 *  - 미니창: 타이틀바 닫기(✕)가 크고 빨간 버튼이며, 최소화 알약에도 끄기(✕)와 복원(⤢)이 있다.
 */
class V023LayoutTest {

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

    private fun parse(name: String): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        return factory.newDocumentBuilder().parse(layoutFile(name))
    }

    private fun idsInOrder(doc: Document): List<String> {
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

    private fun findById(doc: Document, id: String): Element? {
        val all = doc.getElementsByTagName("*")
        for (i in 0 until all.length) {
            val el = all.item(i) as Element
            if (el.getAttribute("android:id") == "@+id/$id" || el.getAttribute("android:id") == "@id/$id") return el
        }
        return null
    }

    private fun isDescendantOf(node: Element, ancestorId: String): Boolean {
        var cur: org.w3c.dom.Node? = node.parentNode
        while (cur != null) {
            val el = cur as? Element
            if (el != null && el.getAttribute("android:id") == "@+id/$ancestorId") return true
            cur = cur.parentNode
        }
        return false
    }

    @Test
    fun firstScreenHasQuickStatusAndOneTouchTogglesAboveTabs() {
        val doc = parse("activity_main.xml")
        val ids = idsInOrder(doc)
        for (id in listOf("quickCard", "textQuickStatus", "btnQuickViewer", "btnQuickSender")) {
            assertTrue("@id/$id 가 없습니다", ids.contains(id))
        }
        // 권한 카드 → 빠른 조작 카드 → 탭 순서(첫 화면에 모두 노출)
        assertTrue(ids.indexOf("checklistCard") < ids.indexOf("quickCard"))
        assertTrue(ids.indexOf("quickCard") < ids.indexOf("tabViewer"))

        val quickViewer = findById(doc, "btnQuickViewer")
        val quickSender = findById(doc, "btnQuickSender")
        assertNotNull(quickViewer)
        assertNotNull(quickSender)
        assertEquals("true", quickViewer!!.getAttribute("android:clickable"))
        assertEquals("true", quickSender!!.getAttribute("android:clickable"))
        assertEquals("true", quickViewer.getAttribute("android:focusable"))
        assertEquals("true", quickSender.getAttribute("android:focusable"))
    }

    @Test
    fun viewerAndSenderStopButtonsAreRedAndClearlyLabelled() {
        val doc = parse("activity_main.xml")
        val stopViewer = findById(doc, "btnStopViewer")
        val stopSender = findById(doc, "btnStopSender")
        assertNotNull(stopViewer)
        assertNotNull(stopSender)

        assertTrue("미니창 끄기 버튼 문구", stopViewer!!.getAttribute("android:text").contains("미니창 끄기"))
        assertEquals("@drawable/bg_danger", stopViewer.getAttribute("android:background"))
        assertEquals("@color/on_danger", stopViewer.getAttribute("android:textColor"))

        assertTrue("송신 중지 버튼 문구", stopSender!!.getAttribute("android:text").contains("송신 중지"))
        assertEquals("@drawable/bg_danger", stopSender.getAttribute("android:background"))
        assertEquals("@color/on_danger", stopSender.getAttribute("android:textColor"))
    }

    @Test
    fun checklistHasClickableHeaderAndCollapsibleBody() {
        val doc = parse("activity_main.xml")
        val header = findById(doc, "checklistHeader")
        val body = findById(doc, "checklistBody")
        assertNotNull("@id/checklistHeader 가 없습니다", header)
        assertNotNull("@id/checklistBody 가 없습니다", body)
        assertEquals("true", header!!.getAttribute("android:clickable"))
        assertTrue("헤더는 체크리스트 카드 안에 있어야 한다", isDescendantOf(header, "checklistCard"))
        assertTrue("본문은 체크리스트 카드 안에 있어야 한다", isDescendantOf(body!!, "checklistCard"))
        for (id in listOf(
            "textCheckAccessibility", "btnFixAccessibility",
            "textCheckOverlay", "btnFixOverlay",
            "textCheckBattery", "btnFixBattery",
            "textCheckProjection", "btnFixProjection"
        )) {
            val el = findById(doc, id)
            assertNotNull("@id/$id", el)
            assertTrue("@id/$id 는 checklistBody 안에 있어야 접힌다", isDescendantOf(el!!, "checklistBody"))
        }
    }

    @Test
    fun advancedSectionsAndHelpAreCollapsedByDefault() {
        val doc = parse("activity_main.xml")
        for (id in listOf("viewerAdvanced", "senderAdvanced", "helpBody")) {
            val el = findById(doc, id)
            assertNotNull("@id/$id 가 없습니다", el)
            assertEquals("@id/$id 는 기본 접힘이어야 한다", "gone", el!!.getAttribute("android:visibility"))
        }
        for (id in listOf("btnToggleViewerAdvanced", "btnToggleSenderAdvanced", "btnToggleHelp")) {
            val el = findById(doc, id)
            assertNotNull("@id/$id 가 없습니다", el)
            assertEquals("true", el!!.getAttribute("android:clickable"))
        }
        // 자주 쓰지 않는 입력(주소·투명도·스트리밍 모드·포트)은 고급 설정 안에 있다
        for (id in listOf("inputWsHome", "inputWsExt", "inputAlpha", "radioWs", "radioMcp")) {
            val el = findById(doc, id)
            assertNotNull("@id/$id", el)
            assertTrue("@id/$id 는 viewerAdvanced 안에 있어야 한다", isDescendantOf(el!!, "viewerAdvanced"))
        }
        for (id in listOf("inputPort", "radioStreamAuto", "inputStreamFps")) {
            val el = findById(doc, id)
            assertNotNull("@id/$id", el)
            assertTrue("@id/$id 는 senderAdvanced 안에 있어야 한다", isDescendantOf(el!!, "senderAdvanced"))
        }
    }

    @Test
    fun frequentViewerControlsStayOutsideAdvancedSection() {
        val doc = parse("activity_main.xml")
        for (id in listOf(
            "profileChips", "btnAddProfile", "btnDeleteProfile",
            "radioHome", "radioExt", "radioAuto",
            "inputDeviceName", "textViewerStatus",
            "btnOverlayPermission", "btnStartViewer", "btnStopViewer"
        )) {
            val el = findById(doc, id)
            assertNotNull("@id/$id", el)
            assertTrue("@id/$id 는 panelViewer 안에 있어야 한다", isDescendantOf(el!!, "panelViewer"))
            assertTrue("@id/$id 는 viewerAdvanced 밖(첫 화면 노출)이어야 한다", !isDescendantOf(el, "viewerAdvanced"))
        }
        for (id in listOf("btnStartSender", "btnStopSender", "btnAccessibility", "btnProjection", "textAddresses")) {
            val el = findById(doc, id)
            assertNotNull("@id/$id", el)
            assertTrue("@id/$id 는 panelSender 안에 있어야 한다", isDescendantOf(el!!, "panelSender"))
            assertTrue("@id/$id 는 senderAdvanced 밖(첫 화면 노출)이어야 한다", !isDescendantOf(el, "senderAdvanced"))
        }
    }

    @Test
    fun overlayTitleBarCloseIsLargeRedAndInTitleBar() {
        val doc = parse("overlay_card.xml")
        val close = findById(doc, "btnClose")
        assertNotNull("@id/btnClose 가 없습니다", close)
        assertTrue("btnClose 는 타이틀 바 안에 있어야 한다", isDescendantOf(close!!, "titleBar"))
        assertEquals("32dp", close.getAttribute("android:layout_width"))
        assertEquals("@drawable/bg_danger", close.getAttribute("android:background"))
        assertEquals("@color/on_danger", close.getAttribute("android:textColor"))
        assertEquals("미니창 끄기", close.getAttribute("android:contentDescription"))
        assertEquals("true", close.getAttribute("android:clickable"))
    }

    @Test
    fun overlayMinimizedPillHasRestoreLabelAndCloseButton() {
        val doc = parse("overlay_card.xml")
        val pill = findById(doc, "minPill")
        val label = findById(doc, "minPillLabel")
        val close = findById(doc, "btnClosePill")
        assertNotNull(pill)
        assertNotNull(label)
        assertNotNull("@id/btnClosePill 이 없습니다", close)

        assertTrue("복원 라벨은 알약 안에 있어야 한다", isDescendantOf(label!!, "minPill"))
        assertTrue("알약 닫기 버튼은 알약 안에 있어야 한다", isDescendantOf(close!!, "minPill"))
        assertEquals("true", label.getAttribute("android:clickable"))
        assertTrue("복원 라벨에 ⤢ 복원 표시", label.getAttribute("android:text").startsWith("⤢"))
        assertEquals("true", close.getAttribute("android:clickable"))
        assertEquals("@drawable/bg_danger", close.getAttribute("android:background"))
        assertEquals("미니창 끄기", close.getAttribute("android:contentDescription"))
    }

    @Test
    fun overlayNavBarHasRotateButton() {
        val doc = parse("overlay_card.xml")
        val rotate = findById(doc, "btnRotate")
        assertNotNull("@id/btnRotate 가 없습니다", rotate)
        assertTrue("회전 버튼은 하단 바 안에 있어야 한다", isDescendantOf(rotate!!, "navBar"))
        assertEquals("true", rotate.getAttribute("android:clickable"))
        assertEquals("가로/세로 전환", rotate.getAttribute("android:contentDescription"))
        assertEquals("⟳", rotate.getAttribute("android:text"))
    }

    @Test
    fun senderPanelHasScreenRotationToggleOutsideAdvanced() {
        val doc = parse("activity_main.xml")
        val btn = findById(doc, "btnSenderRotate")
        assertNotNull("@id/btnSenderRotate 가 없습니다", btn)
        assertTrue("panelSender 안에 있어야 한다", isDescendantOf(btn!!, "panelSender"))
        assertTrue("첫 화면에 노출되어야 한다", !isDescendantOf(btn, "senderAdvanced"))
        assertEquals("true", btn.getAttribute("android:clickable"))
        assertTrue("버튼 문구에 화면 회전 표시", btn.getAttribute("android:text").contains("화면 회전"))
    }
}
