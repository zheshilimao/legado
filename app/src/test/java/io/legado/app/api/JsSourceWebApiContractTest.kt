package io.legado.app.api

import io.legado.app.ProjectSources.repo as readProjectFile
import io.legado.app.api.controller.BookSourceController
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsSourceWebApiContractTest {

    @Test
    fun `web route forwards the script body and opened source URL`() {
        val server = readProjectFile("app/src/main/java/io/legado/app/web/HttpServer.kt")

        assertTrue(server.contains("\"/saveJsSource\" -> BookSourceController.saveJsSource("))
        assertTrue(server.contains("session.parameters[\"openedSourceUrl\"]?.firstOrNull()"))
    }

    @Test
    fun `request boundary rejects unsafe bodies before parsing`() {
        val validHeaders = mapOf(
            "content-type" to "text/plain; charset=utf-8",
            "content-length" to "128",
        )

        assertTrue(BookSourceController.validateJsSourceBody(validHeaders) == null)
        assertFalse(
            BookSourceController.validateJsSourceBody(
                validHeaders + ("content-length" to "1048577")
            )!!.isSuccess
        )
        assertFalse(
            BookSourceController.validateJsSourceBody(
                validHeaders + ("transfer-encoding" to "chunked")
            )!!.isSuccess
        )

        val server = readProjectFile("app/src/main/java/io/legado/app/web/HttpServer.kt")
        val validationIndex = server.indexOf("validateJsSourceBody(")
        val parseBodyIndex = server.indexOf("session.parseBody(files)")
        assertTrue(validationIndex >= 0)
        assertTrue(parseBodyIndex >= 0)
        assertTrue(validationIndex < parseBodyIndex)
        assertTrue(server.contains("postEarlyError("))
        assertTrue(server.contains("preparePostBody("))
        val rejectionBranch = server.substringAfter("requestError != null")
            .substringBefore("uri == \"/restoreBackup\"")
        assertTrue(rejectionBranch.contains("shouldCloseConnection = true"))
        assertTrue(server.contains("response.closeConnection(true)"))
        assertTrue(server.contains("/deleteBookSources"))
        assertTrue(server.contains("/saveRssSource"))
        assertFalse(server.contains("hasValidJsSourceApiToken"))
        assertFalse(server.contains("X-Legado-Token"))
        assertFalse(server.contains("Access-Control-Allow-Origin"))
        val accessCheck = server.indexOf("access.check(session)")
        assertTrue(accessCheck >= 0)
        assertTrue(accessCheck < parseBodyIndex)
    }

    @Test
    fun `controller limits payload timeout and preserves cancellation`() {
        val controller = readProjectFile(
            "app/src/main/java/io/legado/app/api/controller/BookSourceController.kt"
        )
        val timeoutCatch = controller.indexOf("catch (error: TimeoutCancellationException)")
        val cancellationCatch = controller.indexOf("catch (error: CancellationException)")
        val genericCatch = controller.indexOf("catch (error: Exception)")

        assertTrue(controller.contains("JsSourceUpsert.validatePayload(postData)"))
        assertTrue(controller.contains("JS_SOURCE_SAVE_TIMEOUT_MILLIS"))
        assertTrue(controller.contains("JsSourceUpsert.save("))
        assertTrue(timeoutCatch >= 0)
        assertTrue(cancellationCatch > timeoutCatch)
        assertTrue(genericCatch > cancellationCatch)
    }

    @Test
    fun `HTTP server rethrows cancellation before generic errors`() {
        val server = readProjectFile("app/src/main/java/io/legado/app/web/HttpServer.kt")
        val cancellationCatch = server.indexOf("catch (e: CancellationException)")
        assertTrue(cancellationCatch >= 0)
        val genericCatch = server.indexOf("catch (e: Exception)", cancellationCatch)

        assertTrue(genericCatch > cancellationCatch)
        val access = readProjectFile("app/src/main/java/io/legado/app/web/WebAccess.kt")
        assertTrue(access.contains("sec-websocket-protocol"))
        assertTrue(access.contains("\"legado\""))
        val webSocketServer = readProjectFile(
            "app/src/main/java/io/legado/app/web/WebSocketServer.kt"
        )
        assertFalse(access.contains("x-legado-token"))
        assertFalse(access.contains("jsSourceApiTokenRequired"))
        assertFalse(access.contains("hasValidJsSourceWebSocketProtocol"))
        assertTrue(webSocketServer.contains("override fun serve"))
        assertTrue(webSocketServer.contains("access.check(session, socket = true)"))
        assertTrue(webSocketServer.contains("\"/searchBook\""))
        val bookSearchWebSocket = readProjectFile(
            "app/src/main/java/io/legado/app/web/socket/BookSearchWebSocket.kt"
        )
        val bookDebugWebSocket = readProjectFile(
            "app/src/main/java/io/legado/app/web/socket/BookSourceDebugWebSocket.kt"
        )
        val rssDebugWebSocket = readProjectFile(
            "app/src/main/java/io/legado/app/web/socket/RssSourceDebugWebSocket.kt"
        )
        assertFalse(bookSearchWebSocket.contains("matchesJsSourceApiToken"))
        assertFalse(bookSearchWebSocket.contains("searchMap[\"token\"]"))
        assertTrue(bookSearchWebSocket.contains("AUTH_TIMEOUT_MILLIS"))
        assertFalse(bookSearchWebSocket.contains("tokenRequired"))
        assertFalse(bookDebugWebSocket.contains("matchesJsSourceApiToken"))
        assertFalse(bookDebugWebSocket.contains("debugBean[\"token\"]"))
        assertTrue(bookDebugWebSocket.contains("Debug.tryAcquireCallback"))
        assertTrue(bookDebugWebSocket.contains("Debug.cancelDebug(this)"))
        assertTrue(bookDebugWebSocket.contains("cancelOwnedDebug()"))
        assertFalse(bookDebugWebSocket.contains("tokenRequired"))
        assertDebugSocketFailureReleasesOwner(bookDebugWebSocket)
        assertDebugSocketFailureReleasesOwner(rssDebugWebSocket)

        val bookDebugModel = readProjectFile(
            "app/src/main/java/io/legado/app/ui/book/source/debug/BookSourceDebugModel.kt"
        )
        val rssDebugModel = readProjectFile(
            "app/src/main/java/io/legado/app/ui/rss/source/debug/RssSourceDebugModel.kt"
        )
        assertTrue(bookDebugModel.contains("state == -1 || state == 1000"))
        assertTrue(rssDebugModel.contains("state == -1 || state == 1000"))
        assertTrue(bookDebugModel.contains("Debug.cancelDebug(this)"))
        assertTrue(rssDebugModel.contains("Debug.cancelDebug(this)"))
        assertTrue(bookDebugModel.contains("error: ((Throwable) -> Unit)?"))
        assertTrue(rssDebugModel.contains("error: ((Throwable) -> Unit)?"))
        assertTrue(bookDebugModel.contains("error?.invoke(it)"))
        assertTrue(rssDebugModel.contains("error?.invoke(it)"))

        val bookDebugActivity = readProjectFile(
            "app/src/main/java/io/legado/app/ui/book/source/debug/BookSourceDebugActivity.kt"
        )
        val rssDebugActivity = readProjectFile(
            "app/src/main/java/io/legado/app/ui/rss/source/debug/RssSourceDebugActivity.kt"
        )
        assertTrue(bookDebugActivity.contains("error.localizedMessage ?: \"调试失败\""))
        assertTrue(rssDebugActivity.contains("error.localizedMessage ?: \"调试失败\""))

        val debugModel = readProjectFile("app/src/main/java/io/legado/app/model/Debug.kt")
        assertTrue(debugModel.contains("withActiveDebugSession"))
        assertTrue(debugModel.contains("trackDebugTask"))
        assertTrue(debugModel.contains("debugSessionId"))
        assertTrue(debugModel.contains("没有正文章节\", state = -1"))
        assertTrue(
            debugModel.substringAfter("private fun trackDebugTask")
                .contains("tasks.add(task)")
        )
        val sourceActivity = readProjectFile(
            "app/src/main/java/io/legado/app/ui/book/source/manage/BookSourceActivity.kt"
        )
        assertFalse(
            sourceActivity.contains(
                "CheckSource.stop(this)\n                        Debug.finishChecking()"
            )
        )
    }

    @Test
    fun `HTTP log read routes follow the access guard`() {
        val server = readProjectFile("app/src/main/java/io/legado/app/web/HttpServer.kt")
        val accessCheck = server.indexOf("access.check(session)")
        val logsRoute = server.indexOf("\"/getHttpLogs\" -> HttpLogController.getLogs")
        val detailRoute = server.indexOf("\"/getHttpLog\" -> HttpLogController.getLog")

        assertTrue(accessCheck >= 0)
        assertTrue(logsRoute > accessCheck)
        assertTrue(detailRoute > accessCheck)
        assertFalse(server.contains("PROTECTED_HTTP_LOG_READ_ROUTES"))
        assertTrue(server.contains("Method.OPTIONS -> return access.forbidden()"))
        val webHeaders = server.substringAfter("private fun Response.addWebHeaders")
        assertTrue(webHeaders.contains("addHeader(\"Cache-Control\", \"no-store\")"))
        assertFalse(server.contains("/setHttpLogRecording"))
    }

    @Test
    fun `editor delegates persistence to shared upsert`() {
        val activity = readProjectFile(
            "app/src/main/java/io/legado/app/ui/book/source/edit/JsSourceEditActivity.kt"
        )

        assertTrue(activity.contains("JsSourceUpsert.save(text, openedSourceUrl)"))
        assertFalse(activity.contains("private fun preserveUserState"))
        assertFalse(activity.contains("private fun stampSource"))
    }

    @Test
    fun `documentation records endpoint limits and network boundary`() {
        val api = readProjectFile("api.md")
        val updateLog = readProjectFile("app/src/main/assets/updateLog.md")
        val appHelp = readProjectFile("app/src/main/assets/web/help/md/appHelp.md")
        val backupConfig = readProjectFile(
            "app/src/main/java/io/legado/app/help/storage/BackupConfig.kt"
        )
        val manifest = readProjectFile("app/src/main/AndroidManifest.xml")
        val backupRules = readProjectFile("app/src/main/res/xml/backup_rules.xml")
        val extractionRules = readProjectFile(
            "app/src/main/res/xml/data_extraction_rules.xml"
        )
        val webAxios = readProjectFile("modules/web/src/api/axios.ts")
        val webSession = readProjectFile("modules/web/src/api/session.ts")
        val webPageAccess = readProjectFile("modules/web/src/api/pageAccess.js")
        val webApi = readProjectFile("modules/web/src/api/api.ts")
        val webShelf = readProjectFile("modules/web/src/views/BookShelf.vue")
        val sourceEditor = readProjectFile("modules/web/src/views/SourceEditor.vue")
        val chapterContent = readProjectFile("modules/web/src/components/ChapterContent.vue")
        val apiIndex = readProjectFile("modules/web/src/api/index.ts")
        val server = readProjectFile("app/src/main/java/io/legado/app/web/HttpServer.kt")

        assertTrue(api.contains("/saveJsSource"))
        assertTrue(api.contains("1 MiB"))
        assertTrue(api.contains("30 秒"))
        assertTrue(api.contains("text/plain; charset=utf-8"))
        assertTrue(api.contains("去除脚本文本首尾空白"))
        assertTrue(api.contains("其它设置"))
        assertTrue(api.contains("危险操作开关"))
        assertTrue(api.contains("仅接受本机地址的 `Host`"))
        assertTrue(api.contains("可信局域网"))
        assertFalse(api.contains("旧 JSON 书源写入接口"))
        assertTrue(api.contains("/getHttpLogs?limit=50"))
        assertTrue(api.contains("/getHttpLog?id=1"))
        assertTrue(api.contains("8 KiB"))
        assertFalse(api.contains("X-Legado-Token"))
        assertFalse(api.contains("当前访问令牌"))
        assertFalse(api.contains("MCP"))
        assertFalse(api.contains("统一登录"))
        assertFalse(api.contains("HttpOnly"))
        assertFalse(appHelp.contains("MCP 服务"))
        assertFalse(appHelp.contains("访问令牌"))
        assertFalse(appHelp.contains("统一登录"))
        assertTrue(updateLog.contains("「我的」页面移除一些功能及优化布局"))
        assertFalse(backupConfig.contains("PreferKey.jsSourceApiToken"))
        assertFalse(backupConfig.contains("PreferKey.webTokenMirror"))
        assertTrue(backupConfig.contains("PreferKey.webDangerousOps"))
        assertTrue(backupConfig.contains("PreferKey.webLanAccess"))
        assertTrue(manifest.contains("@xml/backup_rules"))
        assertTrue(manifest.contains("@xml/data_extraction_rules"))
        assertFalse(backupRules.contains("js_source_api_credentials.xml"))
        assertFalse(extractionRules.contains("js_source_api_credentials.xml"))
        assertFalse(backupRules.contains("service_auto_start.xml"))
        assertFalse(backupRules.contains("auto_task_cookies.xml"))
        assertTrue(webAxios.contains("url.origin !== location.origin"))
        assertFalse(webAxios.contains("X-Legado-Token"))
        assertFalse(webAxios.contains("ElMessageBox"))
        assertFalse(webAxios.contains("Storage.setItem"))
        assertFalse(webSession.contains("pageAccess"))
        assertFalse(webSession.contains("login"))
        assertFalse(webPageAccess.contains("createPageAccess"))
        assertFalse(webPageAccess.contains("legado.token"))
        assertTrue(webPageAccess.contains("socketProtocols"))
        assertFalse(webApi.contains("apiToken_localStorage_key"))
        assertFalse(webApi.contains("createPageAccess"))
        assertTrue(webApi.contains("new WebSocket(url, socketProtocols())"))
        assertFalse(webShelf.contains("action=\"/logout\""))
        assertFalse(webShelf.contains("webLoginEnabled"))
        assertFalse(sourceEditor.contains("requestSourceApiToken"))
        assertTrue(chapterContent.contains("DOMPurify.sanitize"))
        assertTrue(apiIndex.contains("url.pathname += '/'"))
        assertTrue(server.contains("application/json; charset=utf-8"))
        assertTrue(server.contains("X-Content-Type-Options"))
        assertTrue(server.contains("Content-Security-Policy"))
        assertFalse(server.contains("hasValidTokenStrict"))
        assertFalse(server.contains("jsSourceApiTokenRequired"))
        assertTrue(server.contains("/getJsSourceApiTokenRequired"))
        assertTrue(server.contains("\"/getJsSourceApiTokenRequired\" -> ReturnData().setData(false)"))
        assertFalse(server.contains("X-Legado-Web-Login"))
    }

    @Test
    fun `web source editor supports JavaScript sources and native review rules`() {
        val sourceEditor = readProjectFile("modules/web/src/views/SourceEditor.vue")
        val jsEditor = readProjectFile("modules/web/src/components/JsSourceEditor.vue")
        val form = readProjectFile("modules/web/src/components/SourceTabForm.vue")
        val config = readProjectFile("modules/web/src/config/bookSourceEditConfig.ts")
        val webApi = readProjectFile("modules/web/src/api/api.ts")
        val controller = readProjectFile(
            "app/src/main/java/io/legado/app/api/controller/BookSourceController.kt"
        )

        assertTrue(sourceEditor.contains("JSON 书源"))
        assertTrue(sourceEditor.contains("JavaScript 书源"))
        assertTrue(sourceEditor.contains("JsSourceEditor"))
        assertTrue(jsEditor.contains("API.saveJsSource"))
        assertTrue(jsEditor.contains("text/javascript;charset=utf-8"))
        assertFalse(jsEditor.contains("new Function"))
        assertTrue(webApi.contains("'Content-Type': 'text/plain; charset=utf-8'"))
        assertTrue(webApi.contains("params: { openedSourceUrl }"))
        assertTrue(controller.contains("openedSourceUrl = openedSourceUrl"))
        assertTrue(form.contains("source[namespace] ||= {}"))

        val reviewFields = listOf(
            "enabled",
            "reviewSummaryUrl",
            "summaryListRule",
            "summaryParagraphIndexRule",
            "summaryCountRule",
            "summaryParagraphDataRule",
            "reviewDetailUrl",
            "reviewDetailNextPageUrl",
            "detailListRule",
            "detailIdRule",
            "detailAvatarRule",
            "detailNameRule",
            "detailBadgeRule",
            "detailContentRule",
            "reviewQuoteUrl",
            "replyListRule",
            "replyIdRule",
            "replyAvatarRule",
            "replyNameRule",
            "replyBadgeRule",
            "replyContentRule",
        )
        reviewFields.forEach { field ->
            assertTrue("Missing Web review field: $field", config.contains("id: '$field'"))
        }
        assertFalse(config.contains("id: 'reviewUrl'"))
    }

    @Test
    fun `batch push routes JavaScript sources through the extraction endpoint`() {
        val toolbar = readProjectFile("modules/web/src/components/ToolBar.vue")
        val sourceUtils = readProjectFile("modules/web/src/utils/souce.ts")

        assertTrue(sourceUtils.contains("export const isJsBookSource"))
        val splitIndex = toolbar.indexOf("const jsSources = sources.filter(isJsBookSource)")
        val batchIndex = toolbar.indexOf("API.saveSources(declarativeSources)")
        val singleIndex = toolbar.indexOf("API.saveJsSource(source.mainJs!, source.bookSourceUrl)")
        assertTrue(splitIndex >= 0)
        assertTrue(batchIndex > splitIndex)
        assertTrue(singleIndex > batchIndex)
        assertTrue(toolbar.contains("store.updateSource(getSourceUniqueKey(source), data.data)"))
    }

    @Test
    fun `web debug routes JavaScript sources through the extraction endpoint`() {
        val debug = readProjectFile("modules/web/src/components/SourceDebug.vue")
        val jsIndex = debug.indexOf("isJsBookSource(source)")
        val saveIndex = debug.indexOf("API.saveJsSource(source.mainJs!, source.bookSourceUrl)")
        val debugApiIndex = debug.indexOf("await API.debug(")
        assertTrue(jsIndex >= 0)
        assertTrue(saveIndex > jsIndex)
        assertTrue(debugApiIndex > saveIndex)
        assertTrue(debug.contains("store.changeCurrentSource(data.data)"))
    }

    private fun assertDebugSocketFailureReleasesOwner(source: String) {
        val heartbeat = source.substringAfter("private fun startHeartbeat()")
            .substringBefore("override fun onClose")
        val printLog = source.substringAfter("override fun printLog")
            .substringBefore("private fun cancelOwnedDebug")

        listOf(heartbeat, printLog).forEach { section ->
            val failure = section.substringAfter("}.onFailure {")
            val releaseIndex = failure.indexOf("cancelOwnedDebug()")
            val cancellationIndex = failure.indexOf("if (it is CancellationException) throw it")
            val closeIndex = failure.indexOf("CloseCode.InternalServerError")
            assertTrue(releaseIndex >= 0)
            assertTrue(cancellationIndex > releaseIndex)
            assertTrue(closeIndex > cancellationIndex)
        }
    }
}
