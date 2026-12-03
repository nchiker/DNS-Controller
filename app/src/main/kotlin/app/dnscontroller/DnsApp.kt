package app.dnscontroller

import android.app.Application
import app.dnscontroller.data.AppStore
import app.dnscontroller.system.Coordinator

class DnsApp : Application() {
    val store by lazy { AppStore(this) }
    val coordinator by lazy { Coordinator(this, store) }
    override fun onCreate() { super.onCreate(); coordinator.start() }
}
