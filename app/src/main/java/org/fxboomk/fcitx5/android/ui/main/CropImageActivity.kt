/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024-2026 Fcitx5 for Android Contributors
 */

package org.fxboomk.fcitx5.android.ui.main

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.provider.MediaStore
import android.view.Menu
import android.view.ViewGroup
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContract
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.graphics.drawable.DrawerArrowDrawable
import androidx.appcompat.widget.Toolbar
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import com.canhub.cropper.CropImageOptions
import com.canhub.cropper.CropImageView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.ui.common.withLoadingDialog
import org.fxboomk.fcitx5.android.utils.DefaultAccentColor
import org.fxboomk.fcitx5.android.utils.item
import org.fxboomk.fcitx5.android.utils.parcelable
import org.fxboomk.fcitx5.android.utils.styledColorOrDefault
import org.fxboomk.fcitx5.android.utils.subMenu
import org.fxboomk.fcitx5.android.utils.toast
import splitties.dimensions.dp
import splitties.resources.styledColor
import splitties.views.backgroundColor
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.topPadding
import timber.log.Timber
import java.io.File

class CropImageActivity : AppCompatActivity() {

    companion object {
        const val CROP_OPTIONS = "crop_options"
        const val CROP_RESULT = "crop_result"
    }

    sealed class CropOption : Parcelable {
        abstract val width: Int
        abstract val height: Int

        @Parcelize
        data class New(override val width: Int, override val height: Int) : CropOption()

        @Parcelize
        data class Edit(
            override val width: Int,
            override val height: Int,
            val sourceUri: Uri,
            val initialRect: Rect? = null,
            val initialRotation: Int = 0
        ) : CropOption()
    }

    sealed class CropResult : Parcelable {
        @Parcelize
        data object Fail : CropResult()

        @Parcelize
        data class Success(
            val rect: Rect,
            val rotation: Int,
            val file: File,
            val srcUri: Uri,
            val srcFile: File? = null
        ) : CropResult() {
            // TODO: find some way to transfer large Bitmap without writing to file
            @IgnoredOnParcel
            private var _bitmap: Bitmap? = null
            val bitmap: Bitmap
                get() {
                    _bitmap?.let { return it }
                    return BitmapFactory.decodeFile(file.path).also {
                        _bitmap = it
                        file.delete()
                    }
                }
        }
    }

    class CropContract : ActivityResultContract<CropOption, CropResult>() {
        override fun createIntent(context: Context, input: CropOption): Intent {
            return Intent(context, CropImageActivity::class.java).putExtra(CROP_OPTIONS, input)
        }

        override fun parseResult(resultCode: Int, intent: Intent?): CropResult {
            val result = intent?.parcelable<CropResult.Success>(CROP_RESULT)
            if (resultCode != RESULT_OK || result == null) {
                return CropResult.Fail
            }
            return result
        }
    }

    private lateinit var cropOption: CropOption

    private lateinit var root: ConstraintLayout
    private lateinit var toolbar: Toolbar
    private lateinit var cropView: CropImageView

    private lateinit var sourceImageUri: Uri
    private lateinit var imagePickerLauncher: ActivityResultLauncher<Intent>

    private var cropJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cropOption = intent.parcelable<CropOption>(CROP_OPTIONS) ?: CropOption.New(1, 1)
        imagePickerLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                val uri = result.data?.data
                if (result.resultCode != RESULT_OK || uri == null) {
                    setResult(RESULT_CANCELED)
                    finish()
                    return@registerForActivityResult
                }
                sourceImageUri = uri
                cropView.setImageUriAsync(uri)
            }
        enableEdgeToEdge()
        setupRootView()
        setContentView(root)
        setupCropView(cropOption)
        onBackPressedDispatcher.addCallback {
            setResult(RESULT_CANCELED)
            finish()
        }
        toolbar.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
    }

    private fun setupRootView() {
        toolbar = view(::Toolbar) {
            backgroundColor = styledColor(android.R.attr.colorPrimary)
            elevation = dp(4f)
            navigationIcon = DrawerArrowDrawable(context).apply { progress = 1f }
            setupToolbarMenu(menu)
        }
        cropView = CropImageView(this)
        root = constraintLayout {
            add(toolbar, lParams(matchParent, wrapContent) {
                topOfParent()
                centerHorizontally()
            })
            add(cropView, lParams(matchParent) {
                below(toolbar)
                centerHorizontally()
                bottomOfParent()
            })
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, windowInsets ->
            val statusBars = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navBars = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
            root.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = navBars.left
                rightMargin = navBars.right
                bottomMargin = navBars.bottom
            }
            toolbar.topPadding = statusBars.top
            windowInsets
        }
    }

    private fun setupToolbarMenu(menu: Menu) {
        val iconTint = styledColor(android.R.attr.colorControlNormal)
        menu.item(R.string.rotate, R.drawable.ic_baseline_rotate_right_24, iconTint, true) {
            cropView.rotateImage(90)
        }
        menu.subMenu(R.string.flip, R.drawable.ic_baseline_flip_24, iconTint, true) {
            item(R.string.flip_vertically) {
                cropView.flipImageVertically()
            }
            item(R.string.flip_horizontally) {
                cropView.flipImageHorizontally()
            }
        }
        menu.item(R.string.crop, R.drawable.ic_baseline_check_24, iconTint, true) {
            onCropImage()
        }
    }

    private fun setupCropView(option: CropOption) {
        cropView.setImageCropOptions(
            CropImageOptions(
                // CropImageView
                snapRadius = 0f,
                guidelines = CropImageView.Guidelines.ON_TOUCH,
                showProgressBar = true,
                progressBarColor = styledColorOrDefault(android.R.attr.colorAccent, DefaultAccentColor),
                // CropOverlayView
                borderLineThickness = dp(1f),
                borderCornerOffset = 0f,
            )
        )
        cropView.setAspectRatio(option.width, option.height)
        when (option) {
            is CropOption.New -> {
                launchSystemImagePicker()
            }
            is CropOption.Edit -> {
                sourceImageUri = option.sourceUri
                // TODO: set cropRect and rotatedDegrees at the same time may not work as expected
                // maybe we need a better "CropView"
                cropView.setOnSetImageUriCompleteListener { view, _, _ ->
                    view.cropRect = option.initialRect
                    view.rotatedDegrees = option.initialRotation
                    cropView.setOnSetImageUriCompleteListener(null)
                }
                cropView.setImageUriAsync(option.sourceUri)
            }
        }
    }

    private fun launchSystemImagePicker() {
        val intent = Intent(Intent.ACTION_PICK).apply {
            setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
        }
        imagePickerLauncher.launch(intent)
    }

    private fun onCropImage() {
        if (cropJob?.isActive == true) return
        cropJob = lifecycleScope.withLoadingDialog(this) {
            var tempOutFile: File? = null
            var tempSrcFile: File? = null
            try {
                val bitmap = cropView.getCroppedImage(
                    reqWidth = cropOption.width,
                    reqHeight = cropOption.height,
                    options = CropImageView.RequestSizeOptions.RESIZE_INSIDE,
                )!!
                val rect = cropView.cropRect!!
                val rotation = cropView.rotatedDegrees
                val srcUri = sourceImageUri
                val outputFile = withContext(Dispatchers.IO) {
                    val output = File.createTempFile("cropped", ".png", cacheDir).also {
                        tempOutFile = it
                    }
                    output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    tempSrcFile = runCatching {
                        val extension = contentResolver.getType(srcUri)?.let {
                            android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(it)
                        }?.takeIf { it.isNotBlank() } ?: "img"
                        val src = File.createTempFile("source", ".$extension", cacheDir)
                        val input = contentResolver.openInputStream(srcUri)
                            ?: if (srcUri.scheme == "file") {
                                val srcPath = srcUri.path ?: return@runCatching null
                                File(srcPath).inputStream()
                            } else null
                        if (input == null) return@runCatching null
                        input.use { stream ->
                            src.outputStream().use { output -> stream.copyTo(output) }
                        }
                        src.takeIf { it.length() > 0L }
                    }.getOrNull()
                    output
                }
                val success = CropResult.Success(
                    rect = rect,
                    rotation = rotation,
                    file = outputFile,
                    srcUri = srcUri,
                    srcFile = tempSrcFile
                )
                setResult(RESULT_OK, Intent().putExtras(Bundle().apply { putParcelable(CROP_RESULT, success) }))
            } catch (e: Exception) {
                withContext(NonCancellable + Dispatchers.IO) {
                    tempOutFile?.delete()
                    tempSrcFile?.delete()
                }
                if (e is CancellationException) throw e
                Timber.e("Exception when cropping image: ${e.stackTraceToString()}")
                toast(e)
                setResult(RESULT_CANCELED)
            }
            finish()
        }
    }
}
