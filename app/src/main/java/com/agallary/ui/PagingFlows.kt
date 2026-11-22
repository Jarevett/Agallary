package com.agallary.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import kotlinx.coroutines.flow.Flow

/**
 * 页面自己持有的分页流：cachedIn 用本页的组合作用域，页面离开组合（路由出栈）就连同已加载的页一起释放。
 * 以前在 ViewModel 里 cachedIn(viewModelScope)：每进一次文件夹/相簿/每个搜索词都留下一条永远活着的共享流。
 * 查看器盖在上面时下面的页面保持组合（见 AppNavigation），返回时直接复用已加载的页。
 */
@Composable
fun <T : Any> rememberPagingFlow(key: Any?, factory: () -> Flow<PagingData<T>>): Flow<PagingData<T>> {
    val scope = rememberCoroutineScope()
    return remember(key) { factory().cachedIn(scope) }
}
