package com.nuvio.tv.domain.model

enum class ExperienceMode {
    ESSENTIAL,
    ADVANCED,
    KIDS;

    val isKids: Boolean get() = this == KIDS
}
