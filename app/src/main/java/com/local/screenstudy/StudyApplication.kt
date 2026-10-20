package com.local.screenstudy

import android.app.Application

class StudyApplication : Application() {
    lateinit var graph: StudyGraph
        private set
    override fun onCreate() { super.onCreate(); graph = StudyGraph(this) }
}
