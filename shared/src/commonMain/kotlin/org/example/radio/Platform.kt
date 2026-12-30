package org.example.radio

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
