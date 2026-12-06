package net.ryuya_dev.galaxysettingstools

import java.lang.reflect.Modifier

/** Stock Settings declarations consumed by each optional optimization. */
internal object SettingsFeatureContracts {
    private data class Owner(val name: String, val members: List<String>)

    private fun owner(name: String, vararg members: String) = Owner(name, members.asList())

    private fun verify(loader: ClassLoader, vararg owners: Owner) {
        for (owner in owners) {
            val type = loader.loadClass(owner.name)
            val declarations = buildSet {
                for (field in type.declaredFields) {
                    val prefix = if (Modifier.isStatic(field.modifiers)) "static " else ""
                    add("$prefix${field.name}:${field.type.descriptorString()}")
                }
                for (method in type.declaredMethods) {
                    val prefix = if (Modifier.isStatic(method.modifiers)) "static " else ""
                    val params = method.parameterTypes.joinToString("") { it.descriptorString() }
                    add("$prefix${method.name}($params)${method.returnType.descriptorString()}")
                }
            }
            val missing = owner.members.firstOrNull { it !in declarations }
            check(missing == null) { "${owner.name} member does not match: $missing" }
        }
    }

    fun appsFilter(loader: ClassLoader) = verify(loader,
        owner("com.android.settings.applications.manageapplications.ManageApplications",
            "mListType:I",
        ),
        owner("com.android.settings.applications.manageapplications.ManageApplications\$ApplicationsAdapter",
            "mManageApplications:Lcom/android/settings/applications/manageapplications/ManageApplications;",
            "rebuild()V",
        ),
    )

    fun appsFilterConfirmation(loader: ClassLoader, adapter: Class<*>, resolvedClassName: String? = null): Class<*> {
        // DexKit で構造解決したクラス名を最優先で検証し、未解決時のみ従来候補へフォールバックする。
        val candidates = buildList {
            if (!resolvedClassName.isNullOrEmpty()) add(resolvedClassName)
            add(adapter.name + "\$6")
            add(adapter.name + "\$7")
        }.distinct()
        val matches = candidates.mapNotNull { name ->
            runCatching {
                verify(loader, owner(name,
                    "this\$0:Lcom/android/settings/applications/manageapplications/ManageApplications\$ApplicationsAdapter;",
                    "val\$isSystemSwitch:Landroidx/appcompat/widget/SwitchCompat;",
                    "onClick(Landroid/content/DialogInterface;I)V",
                ))
                loader.loadClass(name).takeIf(android.content.DialogInterface.OnClickListener::class.java::isAssignableFrom)
            }.getOrNull()
        }
        check(matches.size == 1) { "Apps confirmation listener matches: ${matches.size}" }
        return matches.single()
    }

    fun installerFilter(loader: ClassLoader, resolvedCompositeClass: String? = null): String {
        val stateName = "com.android.settingslib.applications.ApplicationsState"
        val appFilter = loader.loadClass("$stateName\$AppFilter")
        val installed = loader.loadClass(stateName).getDeclaredField("FILTER_INSTALLED_APP_BY_USER")
        check(Modifier.isStatic(installed.modifiers) && appFilter.isAssignableFrom(installed.type)) {
            "Installed app filter type does not match: " + installed.type.name
        }
        val compositeName = resolvedCompositeClass?.takeIf { it.isNotEmpty() } ?: "$stateName\$30"

        verify(loader,
            owner(compositeName,
                "\$r8\$classId:I",
                "mUnknownSourcePackageInfos:Ljava/lang/Object;",
                "mUnknownSourcePackageNames:Ljava/lang/Object;",
                "filterApp(Lcom/android/settingslib/applications/ApplicationsState\$AppEntry;)Z",
            ),
            owner("com.android.settings.applications.manageapplications.AppFilterItem",
                "mFilter:Lcom/android/settingslib/applications/ApplicationsState\$AppFilter;",
            ),
            owner("com.android.settings.applications.manageapplications.ManageApplications\$ApplicationsAdapter",
                "mAppFilter:Lcom/android/settings/applications/manageapplications/AppFilterItem;",
                "mCompositeFilter:Lcom/android/settingslib/applications/ApplicationsState\$AppFilter;",
            ),
        )
        return compositeName
    }

    fun storageDeferral(loader: ClassLoader) = verify(loader,
        owner("com.android.settings.applications.manageapplications.ManageApplications",
            "mListType:I",
            "onCreateView(Landroid/view/LayoutInflater;Landroid/view/ViewGroup;Landroid/os/Bundle;)Landroid/view/View;",
            "mApplications:Lcom/android/settings/applications/manageapplications/ManageApplications\$ApplicationsAdapter;",
        ),
        owner("com.android.settings.applications.manageapplications.ManageApplications\$ApplicationsAdapter",
            "mContext:Landroidx/fragment/app/FragmentActivity;",
            "mLastSortMode:I",
            "mResumed:Z",
            "mHasReceivedLoadEntries:Z",
            "mLoadingViewController:Lcom/android/settings/widget/LoadingViewController;",
            "mSession:Lcom/android/settingslib/applications/ApplicationsState\$Session;",
            "mState:Lcom/android/settingslib/applications/ApplicationsState;",
            "getItemCount()I",
            "resume(I)V",
            "onRebuildComplete(Ljava/util/ArrayList;)V",
            "updateLoading()V",
        ),
        owner("com.android.settingslib.applications.ApplicationsState",
            "mEntriesMap:Landroid/util/SparseArray;",
            "mBackgroundHandler:Lcom/android/settingslib/applications/ApplicationsState\$BackgroundHandler;",
        ),
        owner("com.android.settingslib.applications.ApplicationsState\$Session",
            "mFlags:I",
            "mCallbacks:Lcom/android/settingslib/applications/ApplicationsState\$Callbacks;",
            "onPause()V",
        ),
    )

    fun navigation(loader: ClassLoader, resolvedListenerClass: String? = null): String {
        val listenerName = resolvedListenerClass?.takeIf { it.isNotEmpty() }
            ?: "com.samsung.android.settings.navigationbar.NavigationBarGesturePreference\$2"
        verify(loader,
            owner("com.samsung.android.settings.navigationbar.NavigationBarGesturePreference",
                "mNavBarRadioBtn:Landroid/widget/RadioButton;",
                "mNavBarOverlayInteractor:Lcom/samsung/android/settings/navigationbar/NavigationBarOverlayInteractor;",
                "setGestureMode()V",
            ),
            owner(listenerName,
                "this\$0:Lcom/samsung/android/settings/navigationbar/NavigationBarGesturePreference;",
                "onCheckedChanged(Landroid/widget/CompoundButton;Z)V",
            ),
        )
        return listenerName
    }

    fun nightMode(
        loader: ClassLoader,
        resolvedCallbackClass: String? = null,
        resolvedManagerField: String = "val\$uiModeManager",
        resolvedModeField: String = "val\$value",
        resolvedClickClass: String? = null,
        resolvedPrefField: String = "f\$0",
        resolvedValueField: String = "f\$1",
    ) {
        val callbackName = resolvedCallbackClass?.takeIf { it.isNotEmpty() }
            ?: "com.samsung.android.settings.display.controller.SecDarkModePreferenceController\$1"
        val clickName = resolvedClickClass?.takeIf { it.isNotEmpty() }
            ?: "com.samsung.android.settings.widget.SecHorizontalRadioPreference\$\$ExternalSyntheticLambda2"
        verify(loader,
            owner("com.samsung.android.settings.display.controller.SecDarkModePreferenceController",
                "getSelectedValue()Ljava/lang/String;",
                "isDarkModeScheduled()Z",
            ),
            owner(callbackName,
                "run()V",
                "$resolvedManagerField:Landroid/app/UiModeManager;",
                "$resolvedModeField:I",
            ),
            owner("com.samsung.android.settings.widget.SecHorizontalRadioPreference",
                "mCurrentValue:Landroidx/lifecycle/MutableLiveData;",
            ),
            owner(clickName,
                "onClick(Landroid/view/View;)V",
                "$resolvedPrefField:Lcom/samsung/android/settings/widget/SecHorizontalRadioPreference;",
                "$resolvedValueField:Ljava/lang/String;",
            ),
        )
    }

    fun cameraCutout(loader: ClassLoader, resolvedTaskClass: String? = null): String {
        val taskName = resolvedTaskClass?.takeIf { it.isNotEmpty() }
            ?: "com.samsung.android.settings.display.CameraCutoutFragment\$3"
        verify(loader,
            owner("com.samsung.android.settings.display.CameraCutoutFragment",
                "mPackageListTemp:Ljava/util/List;",
            ),
            owner(taskName,
                "this\$0:Lcom/samsung/android/settings/display/CameraCutoutFragment;",
                "loadAppsList()Ljava/util/List;",
                "onPostExecute(Ljava/lang/Object;)V",
            ),
            owner("androidx.picker.model.AppInfoData"),
            owner("androidx.picker.model.AppData\$ListAppDataBuilder",
                "build()Landroidx/picker/model/AppInfoData;",
            ),
        )
        return taskName
    }
}
