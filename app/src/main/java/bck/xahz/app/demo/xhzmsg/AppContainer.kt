package bck.xahz.app.demo.xhzmsg

import android.content.Context
import bck.xahz.app.demo.xhzmsg.data.ArchiveWriter
import bck.xahz.app.demo.xhzmsg.data.ExportService
import bck.xahz.app.demo.xhzmsg.data.IdentityStore
import bck.xahz.app.demo.xhzmsg.data.MessageStore
import bck.xahz.app.demo.xhzmsg.data.RelayConfig
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** 简单的手工依赖容器：没有用 Hilt，避免在手机上构建时多一层注解处理器。 */
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext

    /** 两条线程：一条做数据库与加解密，一条留给 relay 回调后的解析，避免互相卡住。 */
    val ioExecutor: ExecutorService = Executors.newFixedThreadPool(2)

    val identity: IdentityStore by lazy { IdentityStore(appContext) }

    val messageStore: MessageStore by lazy { MessageStore(appContext) }

    val relayConfig: RelayConfig by lazy { RelayConfig(appContext, messageStore) }

    val archive: ArchiveWriter by lazy { ArchiveWriter(appContext) }

    val exportService: ExportService by lazy {
        ExportService(appContext, messageStore, identity, relayConfig)
    }
}
