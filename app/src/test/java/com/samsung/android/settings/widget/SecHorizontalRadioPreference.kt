package com.samsung.android.settings.widget

import android.view.View
import androidx.lifecycle.MutableLiveData
import com.samsung.android.settings.display.controller.SecDarkModePreferenceController

/** 型の検証だけを行うため、ビューや LiveData のインスタンスは生成しない。 */
internal class SecHorizontalRadioPreference {
    @JvmField val mCurrentValue: MutableLiveData<String>? = null
    @JvmField val mViewBoundListener: ViewBoundListener? = null

    class ViewBoundListener {
        @JvmField val controller: SecDarkModePreferenceController? = null
    }
}

internal class `SecHorizontalRadioPreference$$ExternalSyntheticLambda2` : View.OnClickListener {
    @JvmField val `f$0`: SecHorizontalRadioPreference? = null
    @JvmField val `f$1`: String? = null

    override fun onClick(view: View) = Unit
}
