package com.iamsandeshk.kesar

import android.app.Application
import com.iamsandeshk.kesar.data.FilterCatalog
import com.iamsandeshk.kesar.data.Library
import com.iamsandeshk.kesar.data.SettingsStore

class App : Application() {
    val catalog by lazy { FilterCatalog(assets) }
    val library by lazy { Library(this) }
    val settings by lazy { SettingsStore(this) }
}
