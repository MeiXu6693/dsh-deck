package com.meixu6693.dshdeck.harness

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Android adaptations applied to an installed DSH runtime tree.
 *
 * Upstream publishes native artifacts only for linux/darwin/windows. Each block below
 * supplies the artifact the upstream code already looks for on its own platform path,
 * plus two small platform guards Android trips. Idempotent; re-run after every install.
 */
internal object HostRuntimePatches {
    private const val TAG = "DeckHostPatches"
    private const val LINUX_TERMINAL_INSPECTOR =
        "if (platform === \"linux\") return new LinuxProcessInspector(arch, internals);"
    private const val ANDROID_TERMINAL_INSPECTOR =
        "if (platform === \"linux\" || platform === \"android\") return new LinuxProcessInspector(arch, internals);"

    fun apply(context: Context, runtime: File) {
        val modules = File(runtime, "node_modules")
        if (!modules.isDirectory) return
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        runCatching { requireBuiltin(context, modules) }.onFailure { android.util.Log.w(TAG, "require-builtin: " + it.message) }
        runCatching { flock(context, modules) }.onFailure { android.util.Log.w(TAG, "flock: " + it.message) }
        runCatching { AndroidRipgrepPlatform.install(runtime, nativeDir) }.onFailure { android.util.Log.w(TAG, "ripgrep: " + it.message) }
        runCatching { persistenceWithoutHardLinks(modules) }.onFailure { android.util.Log.w(TAG, "persistence: " + it.message) }
        runCatching { nodePty(context, modules) }.onFailure { android.util.Log.w(TAG, "node-pty: " + it.message) }
        runCatching { terminalInspection(modules) }.onFailure { android.util.Log.w(TAG, "terminal inspection: " + it.message) }
    }

    /** Route the existing settings-header action to the Deck editor in Android WebView. */
    fun webSettingsDocument(runtime: File) {
        val source = File(runtime, "node_modules/@deepseek-ai/dsh-client-ui-settings-general/lib/client.js")
        runCatching {
            val request = "this.ctx.remote.settings.openSettingsDocument()"
            val replacement = "(globalThis.DeckSettingsDocument?.open?.() ? {ok:true} : $request)"
            val nativeDialog = "(globalThis.DeckShellBridge?.openSettingsDocument?.() ? {ok:true} : $request)"
            val before = source.readText().replace(nativeDialog, request)
            if (replacement in before) return
            val offset = before.indexOf(request)
            check(offset >= 0 && offset == before.lastIndexOf(request)) { "DSH settings action changed" }
            writeIfChanged(source, before.replaceRange(offset, offset + request.length, replacement))
        }.onFailure { android.util.Log.w(TAG, "Web settings editor: " + it.javaClass.simpleName) }
    }

    /** Use the mounted voice contribution's recognizer and draft insertion even when
     * the original Activity is behind another app. No WebView microphone is opened. */
    fun webComposerVoice(runtime: File) {
        val source = File(runtime, "node_modules/@deepseek-ai/dsh-experimental-client-ui-voice-input/lib/client.js")
        if (!source.isFile) return
        runCatching {
            val before = source.readText()
            if ("deck-preview-voice" in before) return
            val anchor = "const expanded=phase!==`idle`;"
            val overlay = """
                const overlayCapture=(0,react.useRef)(null);
                (0,react.useEffect)(()=>{
                    const reply=(id,status)=>window.DeckPreviewVoiceStatus?.postMessage(JSON.stringify({id,status}));
                    const receive=async(event)=>{
                        if(event.source && event.source!==window) return;
                        let m;
                        try { m=JSON.parse(event.data); } catch { return; }
                        if(m?.type!=='deck-preview-voice'||m.session!==sessionId) return;
                        if(m.action==='begin'){
                            if(!catalog||!usable||locked||current.current||overlayCapture.current){reply(m.id,'unavailable');return;}
                            overlayCapture.current={id:m.id,span:inputActions.captureInsertion(),selection:catalog.selection,
                                maxBytes:Math.min(catalog.maxAudioBytes,44+32000*catalog.maxDurationSeconds),
                                chunks:[],length:0,abort:new AbortController()};
                            reply(m.id,'ready');
                            return;
                        }
                        const take=overlayCapture.current;
                        if(!take||take.id!==m.id) return;
                        if(m.action==='cancel'){take.abort.abort();overlayCapture.current=null;return;}
                        if(m.action==='audio' && !take.finished){
                            take.length+=m.chunk.length;
                            if(take.length>4*Math.ceil(take.maxBytes/3)){
                                overlayCapture.current=null;reply(m.id,'unavailable');return;
                            }
                            take.chunks.push(m.chunk);return;
                        }
                        if(m.action!=='finish'||take.finished) return;
                        take.finished=true;
                        try{
                            const result=await transcribe({audioBase64:take.chunks.join(''),...take.selection},take.abort.signal);
                            if(overlayCapture.current!==take) return;
                            if(!result.ok){reply(m.id,'failed');return;}
                            const text=result.value.text;
                            if(!text){reply(m.id,'empty');return;}
                            if(!inputActions.insertText(text,take.span)){
                                setPending(text);feedback(t('conflict'));reply(m.id,'conflict');return;
                            }
                            reply(m.id,'done');
                        }catch{if(!take.abort.signal.aborted)reply(m.id,'failed');}
                        finally{if(overlayCapture.current===take)overlayCapture.current=null;}
                    };
                    window.addEventListener('message',receive);
                    return ()=>window.removeEventListener('message',receive);
                },[sessionId,inputActions,catalog,usable,locked,transcribe]);
                (0,react.useEffect)(()=>()=>{const take=overlayCapture.current;if(take){
                    take.abort.abort();overlayCapture.current=null;
                    window.DeckPreviewVoiceStatus?.postMessage(JSON.stringify({id:take.id,status:'closed'}));
                }},[sessionId]);
            """.trimIndent()
            writeIfChanged(source, before.replacePatchSite(anchor, overlay + anchor))
        }.onFailure { android.util.Log.w(TAG, "Web overlay voice: " + it.javaClass.simpleName) }
    }

    /** Report the same run state used by the DSH session list, even when the
     * virtual display keeps producing frames after a turn has completed. */
    fun webPreviewSessions(runtime: File) {
        val source = File(runtime, "node_modules/@deepseek-ai/dsh-client-ui-conversation/lib/client.js")
        if (!source.isFile) return
        runCatching {
            val before = source.readText()
            if ("DeckPreviewSessions" in before) return
            val list = "const sessions=ctx.sessions;"
            val monitor = """
                ctx.effect(()=>{
                    const bridge=window.DeckPreviewSessions;
                    if(!bridge) return;
                    let previous;
                    const report=()=>{
                        const state=sessions.list.getSnapshot();
                        if(state.phase!=='ready') return;
                        const active=state.ids.filter(id=>state.byId[id]?.running);
                        const update=JSON.stringify({active});
                        if(previous!==update){previous=update;bridge.postMessage(update);}
                    };
                    const stop=sessions.list.subscribe(report);
                    report();
                    return stop;
                });
            """.trimIndent()
            val picker = "const fileInputRef=(0,react.useRef)(null);"
            val composer = """
                (0,react.useEffect)(()=>{
                    if(occurrence!=='main'||!sessionId) return;
                    const bridge=window.DeckPreviewSessions;
                    bridge?.postMessage(JSON.stringify({opened:sessionId}));
                    return ()=>bridge?.postMessage(JSON.stringify({closed:sessionId}));
                },[sessionId,occurrence]);
            """.trimIndent()
            writeIfChanged(source, before.replacePatchSite(list, list + monitor)
                .replacePatchSite(picker, composer + picker))
        }.onFailure { android.util.Log.w(TAG, "Web preview sessions: " + it.javaClass.simpleName) }
    }

    /** Address the mounted main composer and return the result of its normal file intake. */
    fun webComposerShare(runtime: File) {
        val source = File(runtime, "node_modules/@deepseek-ai/dsh-client-ui-conversation/lib/client.js")
        if (!source.isFile) return
        runCatching {
            val before = source.readText()
            val event = "deck-composer-share"
            if (event in before) return
            val intake = "if(rejected!==null)showToast(rejected)},[uploadDenied,"
            val picker = "const fileInputRef=(0,react.useRef)(null);"
            val listener = """
                (0,react.useEffect)(() => {
                    if (sessionId === undefined || occurrence !== 'main') return;
                    const receive = ({detail}) => {
                        if (detail?.sessionId !== sessionId || detail.result !== undefined) return;
                        const composer = gate.current;
                        if (!composer.canAcceptDrop) return;
                        if (detail.files.length) {
                            detail.result = composer.intakeFiles(detail.files);
                        } else if (inputActions?.insertText(detail.text, inputActions.captureInsertion())) {
                            detail.result = null;
                        }
                    };
                    document.addEventListener('$event', receive);
                    return () => document.removeEventListener('$event', receive);
                }, [sessionId, occurrence, inputActions]);
            """.trimIndent()
            val after = before
                .replacePatchSite(intake, "if(rejected!==null)showToast(rejected);return rejected},[uploadDenied,")
                .replacePatchSite(picker, listener + picker)
            writeIfChanged(source, after)
        }.onFailure { android.util.Log.w(TAG, "Web composer share: " + it.message) }
    }

    /** Deck creates this DSH home before starting the host. Sync attachment entries below it. */
    fun attachmentStorage(runtime: File, bionic: Boolean) {
        val source = File(runtime, "node_modules/@deepseek-ai/dsh-attachment-local/lib/index.js")
        if (!source.isFile) return
        runCatching {
            val before = source.readText()
            val boundary = "await ensureDurableDirectory(home, parse(home).root);"
            val deckBoundary = "if (home !== process.env.DECK_ATTACHMENT_HOME) " + boundary
            var after = if (deckBoundary in before) before else before.replacePatchSite(boundary, deckBoundary)
            if (bionic && "deckPublishNoReplace" !in after) {
                // Android app data disallows hard-link publication. Move the synced staging file
                // without replacing an existing digest. Alias publication needs its own staging file.
                val aliasStart = "async function publishImmutableAlias(root, source, target, sha256) {"
                val aliasEnd = "async function stageImmutableObject(root, data, signal) {"
                val start = after.indexOf(aliasStart)
                val end = after.indexOf(aliasEnd)
                check(start >= 0 && end > start) { "DSH attachment alias changed" }
                val alias = """
                    $aliasStart
                        const staged = await stageImmutableObject(root, createReadStream(source));
                        if (staged.sha256 !== sha256) {
                            await removeTemporary(staged.path);
                            throw new AttachmentError("Stored attachment failed integrity verification.", "ATTACHMENT_CORRUPT");
                        }
                        await publishStagedObject(root, target, staged);
                    }

                """.trimIndent()
                after = after.replaceRange(start, end, alias + "\n")
                    .replacePatchSite("await link(staged.path, target);", "deckPublishNoReplace(staged.path, target);")
                    .replacePatchSite("await unlink(staged.path);", "await removeTemporary(staged.path);")
                after = publishNoReplaceHelper + after.replace("chmod, link, mkdir, open, readFile, rename, rm, unlink, writeFile", "chmod, mkdir, open, readFile, rename, rm, unlink, writeFile")
            }
            writeIfChanged(source, after)
        }.onFailure { android.util.Log.w(TAG, "Attachment storage: " + it.message) }
    }

    private fun String.replacePatchSite(original: String, replacement: String): String {
        val offset = indexOf(original)
        check(offset >= 0 && offset == lastIndexOf(original)) { "DSH patch site changed: $original" }
        return replaceRange(offset, offset + original.length, replacement)
    }

    /** Problems that make this runtime unusable on bionic; empty means ready to activate. */
    fun verify(context: Context, runtime: File): List<String> {
        val modules = File(runtime, "node_modules")
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val problems = mutableListOf<String>()
        fun need(path: String) { if (!File(runtime, path).isFile) problems += "missing " + path }
        need("node_modules/node-addon-require-builtin-android-arm64/prebuilt/android-arm64-napi-v9.node")
        need("node_modules/@deepseek-ai/node-addon-system-android-arm64/bin/system.node")
        need("node_modules/node-pty/prebuilds/android-arm64/pty.node")
        if (terminalRunner(modules)?.readText()?.contains(ANDROID_TERMINAL_INSPECTOR) != true) {
            problems += "Android terminal inspector missing"
        }
        val flock = File(modules, "@deepseek-ai/node-addon-system/lib/flock.js")
        if (flock.isFile && !flock.readText().contains("platform !== \"android\"") && !flock.readText().contains("platform !== 'android'")) {
            problems += "flock.js platform guard not widened"
        }
        val persistence = File(modules, "@deepseek-ai/dsh-session-persistence-jsonl/lib/index.js")
        if (!persistence.isFile || !persistence.readText().contains("deckPublishNoReplace")) problems += "JSONL publish patch missing"
        val rg = File(runtime, "node_modules/@vscode/ripgrep-android-arm64/bin/rg")
        if (!rg.exists()) problems += "ripgrep platform package missing"
        if (!File(nativeDir, "libnodebionic.so").isFile) problems += "libnodebionic.so missing from nativeLibraryDir"
        if (!File(nativeDir, "libdeckrg.so").isFile) problems += "libdeckrg.so missing from nativeLibraryDir"
        return problems
    }

    private fun requireBuiltin(context: Context, modules: File) {
        val dir = File(modules, "node-addon-require-builtin-android-arm64")
        File(dir, "prebuilt").mkdirs()
        copyAsset(context, "harness/android/require_builtin.node", File(dir, "prebuilt/android-arm64-napi-v9.node"))
        writeIfChanged(File(dir, "package.json"), JSONObject()
            .put("name", "node-addon-require-builtin-android-arm64").put("version", "0.1.10")
            .put("description", "Deck-built Android arm64 native addon package for node-addon-require-builtin.")
            .put("main", "./index.js").put("os", JSONArray().put("android")).put("cpu", JSONArray().put("arm64"))
            .put("license", "MIT").toString(2) + "\n")
        writeIfChanged(File(dir, "prebuilds.json"), JSONObject().put("platform", "android-arm64")
            .put("binaries", JSONArray().put(JSONObject().put("backend", "napi").put("abi", "napi-v9")
                .put("binaryTag", "napi-v9").put("node", ">=20").put("path", "prebuilt/android-arm64-napi-v9.node")))
            .toString(2) + "\n")
        writeIfChanged(File(dir, "index.js"), "'use strict';\n\nconst { loadPrebuild } = require('node-addon-native-custom-loader');\n\nmodule.exports = loadPrebuild(__dirname);\n")
    }

    private fun flock(context: Context, modules: File) {
        val dir = File(modules, "@deepseek-ai/node-addon-system-android-arm64")
        File(dir, "bin").mkdirs()
        copyAsset(context, "harness/android/system.node", File(dir, "bin/system.node"))
        writeIfChanged(File(dir, "package.json"), JSONObject()
            .put("name", "@deepseek-ai/node-addon-system-android-arm64").put("version", "0.1.2")
            .put("description", "Deck-built Android arm64 system addons (flock).").put("license", "MIT")
            .toString(2) + "\n")
        val source = File(modules, "@deepseek-ai/node-addon-system/lib/flock.js")
        if (!source.isFile) return
        val before = source.readText()
        if (before.contains("platform !== 'android'") || before.contains("platform !== \"android\"")) return
        var text = before.replace("if (platform !== 'linux' && platform !== 'darwin') {",
            "if (platform !== 'linux' && platform !== 'darwin' && platform !== 'android') {")
        if (text == before) text = before.replace("if (platform !== \"linux\" && platform !== \"darwin\") {",
            "if (platform !== \"linux\" && platform !== \"darwin\" && platform !== \"android\") {")
        if (text == before) android.util.Log.w(TAG, "flock.js platform guard not found") else source.writeText(text)
    }

    private fun terminalRunner(modules: File): File? =
        File(modules, "@deepseek-ai/dsh-subprocess-local/lib").listFiles()
            ?.singleOrNull { it.isFile && it.name.startsWith("runner-launch-") && it.extension == "js" }

    private fun terminalInspection(modules: File) {
        val source = checkNotNull(terminalRunner(modules)) { "DSH terminal runner not found" }
        val before = source.readText()
        if (ANDROID_TERMINAL_INSPECTOR in before) return
        val offset = before.indexOf(LINUX_TERMINAL_INSPECTOR)
        check(offset >= 0 && offset == before.lastIndexOf(LINUX_TERMINAL_INSPECTOR)) {
            "DSH terminal inspector selector changed"
        }
        // The Linux inspector reads /proc for the PTY’s own process group on Android too.
        source.writeText(before.replaceRange(offset, offset + LINUX_TERMINAL_INSPECTOR.length, ANDROID_TERMINAL_INSPECTOR))
    }

    /** node-pty only ships linux/darwin/windows prebuilds; this is the Android arm64 build. */
    private fun nodePty(context: Context, modules: File) {
        val dir = File(modules, "node-pty/prebuilds/android-arm64")
        dir.mkdirs()
        copyAsset(context, "harness/android/pty.node", File(dir, "pty.node"))
    }

    /**
     * Android SELinux denies link(2) in app data, so the JSONL store cannot use upstream's
     * hard-link publish. renameat2(RENAME_NOREPLACE), exposed by our system addon, keeps
     * both guarantees: the target appears only as a complete file and an existing target
     * is never replaced. The temp file is already fsynced by upstream before the publish.
     */
    private fun persistenceWithoutHardLinks(modules: File) {
        val source = File(modules, "@deepseek-ai/dsh-session-persistence-jsonl/lib/index.js")
        if (!source.isFile) return
        val before = source.readText()
        if (before.contains("deckPublishNoReplace")) return
        var text = before.replace("await internals.fs.link(staged, currentPath);",
            "await deckPublishNoReplace(staged, currentPath);")
        text = text.replace("await link(tmp, finalPath);", "await deckPublishNoReplace(tmp, finalPath);")
        // Runtimes patched by the earlier copyFile/rename attempt are upgraded in place.
        text = text.replace("await internals.fs.copyFile(staged, currentPath, 1);",
            "await deckPublishNoReplace(staged, currentPath);")
        text = text.replace("await rename(tmp, finalPath);", "await deckPublishNoReplace(tmp, finalPath);")
        if (text == before) {
            android.util.Log.w(TAG, "persistence link sites not found")
            return
        }
        source.writeText(publishNoReplaceHelper + text)
    }

    private val publishNoReplaceHelper = listOf(
            "import { createRequire as __deckCreateRequire } from \"node:module\";",
            "const __deckNative = __deckCreateRequire(import.meta.url)(\"../../node-addon-system-android-arm64/bin/system.node\");",
            "function deckPublishNoReplace(src, dst) {",
            "  const rc = __deckNative.renameNoReplace(src, dst);",
            "  if (rc === 0) return;",
            "  const code = rc === -17 ? \"EEXIST\" : \"EIO\";",
            "  const error = new Error(\"renameat2: \" + code);",
            "  error.code = code;",
            "  error.errno = rc;",
            "  throw error;",
            "}",
            "",
        ).joinToString("\n")

    private fun copyAsset(context: Context, asset: String, target: File) {
        val bytes = context.assets.open(asset).use { it.readBytes() }
        if (target.isFile && target.length() == bytes.size.toLong() && target.readBytes().contentEquals(bytes)) return
        target.parentFile?.mkdirs()
        target.writeBytes(bytes)
    }

    private fun writeIfChanged(target: File, content: String) {
        if (target.isFile && target.readText() == content) return
        target.parentFile?.mkdirs()
        target.writeText(content)
    }
}