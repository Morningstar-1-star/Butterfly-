package com.example

import android.content.Context

/** Minimal holder for restored Butterfly v1 extractors that read appContext globally. */
object MainApplication {
    @Volatile
    lateinit var appContext: Context
}
