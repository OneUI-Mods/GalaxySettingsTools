package com.samsung.android.settings.display

/** カメラ領域設定のフラグメントとアプリ一覧ローダーの宣言を再現する。 */
internal class CameraCutoutFragment {
    @JvmField val mPackageListTemp: List<*>? = null

    class CutoutAppListLoader {
        @JvmField val `this$0`: CameraCutoutFragment? = null

        fun loadAppsList(): List<*> = emptyList<Any>()
        fun onPostExecute(result: Any?) = Unit
    }
}
