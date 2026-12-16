package com.polyphemus.agent.sandbox

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import uniffi.polyphemus_sandbox.SandboxHandle

/** Runs the model's SQL and scripts in an isolated process: no files, network or permissions. */
class SandboxService : Service() {
    @Volatile private var loaded: SandboxHandle? = null

    private val binder = object : ISandbox.Stub() {
        override fun load(tables: ParcelFileDescriptor): String? = try {
            val json = ParcelFileDescriptor.AutoCloseInputStream(tables).use { it.readBytes() }
            val next = SandboxHandle.open(json)
            loaded.also { loaded = next }?.close()
            null
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }

        override fun query(sql: String, maxRows: Int): String =
            loaded?.query(sql, maxRows.coerceAtLeast(0).toUInt()) ?: NOT_LOADED

        override fun run(code: String): String = loaded?.run(code) ?: NOT_LOADED
    }

    override fun onBind(intent: Intent): IBinder = binder

    /** Nothing of the record outlives the last client. */
    override fun onUnbind(intent: Intent): Boolean {
        Process.killProcess(Process.myPid())
        return false
    }

    private companion object {
        const val NOT_LOADED = """{"ok":false,"text":"no data loaded"}"""
    }
}
