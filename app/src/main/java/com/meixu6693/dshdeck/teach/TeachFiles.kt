package com.meixu6693.dshdeck.teach

import com.meixu6693.dshdeck.core.learn.teach.TeachCodec
import com.meixu6693.dshdeck.core.learn.teach.TeachSession
import com.meixu6693.dshdeck.core.learn.teach.TeachSkill
import com.meixu6693.dshdeck.core.learn.teach.TeachTrace
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 一份示范轨迹，含归纳步骤和 Harness 审阅用的脱敏原始动作。 */
class TeachFiles(dir: File) {
    private val root = File(dir, "teach")
    private val file = File(root, "session.json")

    @Synchronized fun load(): TeachSession? {
        if (!file.isFile) return null
        val text = try {
            file.readText()
        } catch (e: Exception) {
            delete()
            return null
        }
        val session = try {
            TeachCodec.decode(text)
        } catch (e: Exception) {
            delete()
            return null
        }
        if (!TeachSkill.ID.matches(session.id)) {
            delete()
            return null
        }
        val redacted = TeachTrace.redactStored(session)
        if (redacted != session) runCatching { save(redacted) }
        return redacted
    }

    @Synchronized fun save(session: TeachSession) {
        if (!TeachSkill.ID.matches(session.id)) return
        root.mkdirs()
        val tmp = File(root, "session.json.tmp")
        tmp.writeText(TeachCodec.encode(session))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    @Synchronized fun delete() {
        root.deleteRecursively()
    }
}
