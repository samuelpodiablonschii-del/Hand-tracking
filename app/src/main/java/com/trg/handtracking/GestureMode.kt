package com.trg.handtracking
enum class GestureMode(val title: String, val description: String) {
    ANIME("Anime Gestures", "Recognise hand signs and gesture sequences"),
    GAMING("Hand Gaming", "Map hand movement to game input"),
    CONTROL("Gesture Control", "Trigger app actions with gestures"),
    STUDIO("Tracking Studio", "Inspect both hands and 21 landmarks"),
    MAGIC("Magic Effects", "Attach visual effects to tracked hands"),
    CUSTOM("Custom Gestures", "Record and name your own gestures")
}
