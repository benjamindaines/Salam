package eu.siacs.conversations.ui;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.View;
import android.view.WindowInsets;
import android.view.OrientationEventListener;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;

import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.FocusMeteringAction;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.MeteringPoint;
import androidx.camera.core.MeteringPointFactory;
import androidx.camera.core.SurfaceOrientedMeteringPointFactory;
import androidx.camera.core.AspectRatio;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.video.FileOutputOptions;
import androidx.camera.video.Quality;
import androidx.camera.video.QualitySelector;
import androidx.camera.video.Recorder;
import androidx.camera.video.Recording;
import androidx.camera.video.VideoCapture;
import androidx.camera.video.VideoRecordEvent;
import androidx.camera.view.PreviewView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;

import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.persistance.FileBackend;

import android.graphics.Bitmap;
import android.graphics.Matrix;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;

public class CameraActivity extends AppCompatActivity {

    public static final int CAMERA_REQUEST_CODE = 31425;
    public static final String EXTRA_PHOTO_URI = "photo_uri";
    public static final String EXTRA_VIDEO_URI = "video_uri";
    public static final String EXTRA_FRONT_CAMERA = "front_camera";
    public static final String EXTRA_START_VIDEO = "start_video";

    private static final int REQUEST_PERMISSIONS = 100;
    private static final long LONG_PRESS_DELAY = 500L;
    private static final float LOCK_SLIDE_THRESHOLD = 300f;
    private static final float SWIPE_FLIP_THRESHOLD = 150f;

    private PreviewView previewView;
    private ImageCapture imageCapture;
    private VideoCapture<Recorder> videoCapture;
    private Recording activeRecording;
    private ProcessCameraProvider cameraProvider;
    private Camera activeCamera;
    private Preview activePreview;
    private int flashMode = ImageCapture.FLASH_MODE_OFF;
    private boolean isBackCamera = true;
    private boolean isLocked = false;
    private boolean isRecording = false;
    private boolean torchOn = false;
    private boolean recordingCancelled = false;

    private ImageButton flashButton;
    private ImageButton flipCameraButton;
    private View shutterInner;
    private View shutterOuter;
    private FrameLayout shutterButton;
    private TextView recordingTimerText;
    private ImageView lockIcon;
    private View focusRing;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private long recordingStartTime;
    private float shutterDownX;
    private float shutterDownY;
    private boolean longPressTriggered;
    private boolean shutterTouchActive;
    private boolean photoCapturePending;

    private File pendingVideoFile;
    private final java.util.concurrent.ExecutorService captureExecutor = Executors.newSingleThreadExecutor();
    private ScaleGestureDetector scaleGestureDetector;
    private OrientationEventListener orientationListener;
    private int currentDisplayRotation = 0;
    private int currentDeviceOrientation = 0;

    private final Runnable timerRunnable = new Runnable() {
        @Override
        public void run() {
            if (isRecording) {
                long elapsed = System.currentTimeMillis() - recordingStartTime;
                long seconds = (elapsed / 1000) % 60;
                long minutes = (elapsed / 1000) / 60;
                recordingTimerText.setText(String.format(Locale.US, "%02d:%02d", minutes, seconds));
                handler.postDelayed(this, 500);
            }
        }
    };

    private final Runnable longPressRunnable = () -> {
        longPressTriggered = true;
        startVideoRecording();
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        setContentView(R.layout.activity_camera);

        // Capture all input at the activity level: the camera is driven purely
        // by touch + hardware-key shortcuts, so no view should ever take focus.
        // Without this, the first key press leaves touch mode and the framework
        // auto-highlights the first focusable control (the X button).
        final View contentRoot = findViewById(android.R.id.content);
        if (contentRoot instanceof android.view.ViewGroup vg) {
            vg.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }

        previewView = findViewById(R.id.preview_view);
        flashButton = findViewById(R.id.flash_button);
        flipCameraButton = findViewById(R.id.flip_camera_button);
        shutterButton = findViewById(R.id.shutter_button);
        shutterInner = findViewById(R.id.shutter_inner);
        shutterOuter = findViewById(R.id.shutter_outer);
        recordingTimerText = findViewById(R.id.recording_timer);
        lockIcon = findViewById(R.id.lock_icon);
        focusRing = findViewById(R.id.focus_ring);

        findViewById(R.id.close_button).setOnClickListener(v -> {
            setResult(RESULT_CANCELED);
            finish();
        });

        final View bottomBar = findViewById(R.id.bottom_bar);
        bottomBar.setOnApplyWindowInsetsListener((v, insets) -> {
            int navBarHeight = insets.getSystemWindowInsetBottom();
            int basePadding = (int) (24 * getResources().getDisplayMetrics().density);
            v.setPadding(
                    v.getPaddingLeft(),
                    v.getPaddingTop(),
                    v.getPaddingRight(),
                    basePadding + navBarHeight);
            return insets;
        });

        flashButton.setOnClickListener(v -> toggleFlash());
        flipCameraButton.setOnClickListener(v -> flipCamera());
        setupShutterButton();
        setupPreviewGestures();

        orientationListener = new OrientationEventListener(this) {
            @Override
            public void onOrientationChanged(int orientation) {
                if (orientation == ORIENTATION_UNKNOWN) return;
                int snapped;
                if (orientation >= 315 || orientation < 45) {
                    snapped = 0;
                } else if (orientation >= 45 && orientation < 135) {
                    snapped = 270;
                } else if (orientation >= 135 && orientation < 225) {
                    snapped = 180;
                } else {
                    snapped = 90;
                }
                // Raw device orientation for photo rotation
                int rawSnapped;
                if (orientation >= 315 || orientation < 45) rawSnapped = 0;
                else if (orientation >= 45 && orientation < 135) rawSnapped = 90;
                else if (orientation >= 135 && orientation < 225) rawSnapped = 180;
                else rawSnapped = 270;
                currentDeviceOrientation = rawSnapped;

                if (snapped != currentDisplayRotation) {
                    currentDisplayRotation = snapped;
                    rotateButtons(snapped);
                }
            }
        };
        orientationListener.enable();

        if (hasRequiredPermissions()) {
            startCamera();
        } else {
            ActivityCompat.requestPermissions(
                    this,
                    new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO},
                    REQUEST_PERMISSIONS);
        }
    }

    private void rotateButtons(int degrees) {
        float rotation = degrees;
        long duration = 300;
        flashButton.animate().rotation(rotation).setDuration(duration).start();
        flipCameraButton.animate().rotation(rotation).setDuration(duration).start();
        lockIcon.animate().rotation(rotation).setDuration(duration).start();

        // Reposition timer to stay centered in the user's actual view
        final float density = getResources().getDisplayMetrics().density;
        final int margin = (int) (64 * density);
        FrameLayout.LayoutParams timerParams = (FrameLayout.LayoutParams) recordingTimerText.getLayoutParams();
        timerParams.setMargins(0, 0, 0, 0);
        switch (degrees) {
            case 90 -> {
                timerParams.gravity = android.view.Gravity.END | android.view.Gravity.CENTER_VERTICAL;
                timerParams.setMarginEnd(margin);
            }
            case 270 -> {
                timerParams.gravity = android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL;
                timerParams.setMarginStart(margin);
            }
            case 180 -> {
                timerParams.gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
                timerParams.topMargin = margin;
            }
            default -> {
                timerParams.gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
                timerParams.topMargin = margin;
            }
        }
        recordingTimerText.setLayoutParams(timerParams);
        recordingTimerText.animate().rotation(rotation).setDuration(duration).start();
    }

    private boolean hasRequiredPermissions() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                        == PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                        == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_PERMISSIONS) {
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera();
            } else {
                Toast.makeText(this, "Camera permission required", Toast.LENGTH_SHORT).show();
                finish();
            }
        }
    }

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> cameraProviderFuture =
                ProcessCameraProvider.getInstance(this);
        cameraProviderFuture.addListener(
                () -> {
                    try {
                        ProcessCameraProvider cameraProvider = cameraProviderFuture.get();
                        bindCameraUseCases(cameraProvider);
                        updateFlashVisibility();
                    } catch (ExecutionException | InterruptedException e) {
                        Log.e(Config.LOGTAG, "Camera initialization failed", e);
                    }
                },
                ContextCompat.getMainExecutor(this));
    }

    private void bindCameraUseCases(ProcessCameraProvider provider) {
        this.cameraProvider = provider;
        provider.unbindAll();

        CameraSelector cameraSelector =
                isBackCamera
                        ? CameraSelector.DEFAULT_BACK_CAMERA
                        : CameraSelector.DEFAULT_FRONT_CAMERA;

        activePreview = new Preview.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_16_9)
                .build();
        activePreview.setSurfaceProvider(previewView.getSurfaceProvider());
        previewView.setScaleType(PreviewView.ScaleType.FIT_CENTER);

        imageCapture =
                new ImageCapture.Builder()
                        .setTargetAspectRatio(AspectRatio.RATIO_16_9)
                        .setFlashMode(flashMode)
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build();

        // Reuse videoCapture across flips so persistent recording survives rebind
        if (videoCapture == null) {
            Recorder recorder =
                    new Recorder.Builder()
                            .setQualitySelector(
                                    QualitySelector.from(
                                            Quality.HD,
                                            androidx.camera.video.FallbackStrategy
                                                    .lowerQualityOrHigherThan(Quality.SD)))
                            .build();
            videoCapture = new VideoCapture.Builder<>(recorder)
                    .setMirrorMode(androidx.camera.core.MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
                    .build();
        }

        try {
            activeCamera = provider.bindToLifecycle(
                    this, cameraSelector, activePreview, imageCapture, videoCapture);
        } catch (Exception e) {
            Log.e(Config.LOGTAG, "Failed to bind camera use cases", e);
            try {
                provider.unbindAll();
                activeCamera = provider.bindToLifecycle(
                        this, cameraSelector, activePreview, imageCapture);
                videoCapture = null;
            } catch (Exception e2) {
                Log.e(Config.LOGTAG, "Failed to bind camera even without video", e2);
            }
        }

    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupShutterButton() {
        shutterButton.setOnTouchListener(
                (v, event) -> {
                    switch (event.getAction()) {
                        case MotionEvent.ACTION_DOWN:
                            if (isRecording && isLocked) {
                                stopVideoRecording();
                                longPressTriggered = true;
                                return true;
                            }
                            shutterDownX = event.getRawX();
                            shutterDownY = event.getRawY();
                            longPressTriggered = false;
                            shutterTouchActive = true;
                            handler.postDelayed(longPressRunnable, LONG_PRESS_DELAY);
                            animateShutterDown();
                            return true;

                        case MotionEvent.ACTION_MOVE:
                            if (isRecording && !isLocked) {
                                float dx = event.getRawX() - shutterDownX;
                                float dy = event.getRawY() - shutterDownY;
                                float leftDist = -dx;
                                if (leftDist > LOCK_SLIDE_THRESHOLD) {
                                    lockRecording();
                                } else if (leftDist > 0) {
                                    float progress = Math.min(1f, leftDist / LOCK_SLIDE_THRESHOLD);
                                    float rotation = progress * 30f;
                                    lockIcon.setRotation(currentDisplayRotation - rotation);
                                    lockIcon.setScaleX(1f + progress * 0.3f);
                                    lockIcon.setScaleY(1f + progress * 0.3f);
                                    if (progress > 0.5f) {
                                        lockIcon.setImageResource(R.drawable.ic_lock_24dp);
                                    } else {
                                        lockIcon.setImageResource(R.drawable.ic_lock_open_outline_24dp);
                                    }
                                }
                                // Only zoom when not sliding horizontally to lock
                                if (activeCamera != null && Math.abs(dx) < LOCK_SLIDE_THRESHOLD * 0.3f) {
                                    float zoomDelta = -dy / 500f;
                                    float currentZoom = activeCamera.getCameraInfo()
                                            .getZoomState().getValue().getLinearZoom();
                                    float newZoom = Math.max(0f, Math.min(1f,
                                            currentZoom + zoomDelta));
                                    activeCamera.getCameraControl()
                                            .setLinearZoom(newZoom);
                                }
                                shutterDownY = event.getRawY();
                            }
                            return true;

                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            shutterTouchActive = false;
                            handler.removeCallbacks(longPressRunnable);
                            animateShutterUp();
                            if (isRecording && isLocked) {
                                // Locked — keep recording, tap again to stop
                            } else if (isRecording) {
                                stopVideoRecording();
                            } else if (!longPressTriggered && !photoCapturePending) {
                                // Quick tap — take photo instantly via preview bitmap
                                takePhoto();
                            }
                            return true;
                    }
                    return true;
                });
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupPreviewGestures() {
        scaleGestureDetector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        if (activeCamera == null) return true;
                        float currentZoom = activeCamera.getCameraInfo()
                                .getZoomState().getValue().getLinearZoom();
                        float delta = (detector.getScaleFactor() - 1f);
                        float newZoom = Math.max(0f, Math.min(1f, currentZoom + delta));
                        activeCamera.getCameraControl().setLinearZoom(newZoom);
                        return true;
                    }
                });

        previewView.setOnTouchListener(new View.OnTouchListener() {
            private float startX, startY;
            private boolean swiped;
            private boolean wasScaling;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                scaleGestureDetector.onTouchEvent(event);
                if (scaleGestureDetector.isInProgress()) {
                    wasScaling = true;
                    return true;
                }

                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = event.getX();
                        startY = event.getRawY();
                        swiped = false;
                        wasScaling = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!swiped && !wasScaling) {
                            float dy = Math.abs(event.getRawY() - startY);
                            if (dy > SWIPE_FLIP_THRESHOLD) {
                                swiped = true;
                                flipCamera();
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!swiped && !wasScaling) {
                            focusOnPoint(event.getX(), event.getY());
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        return true;
                }
                return false;
            }
        });
    }

    private void focusOnPoint(float x, float y) {
        if (activeCamera == null) return;

        // Show focus ring at tap location
        float ringSize = focusRing.getWidth();
        focusRing.setTranslationX(x + previewView.getLeft() - ringSize / 2f);
        focusRing.setTranslationY(y + previewView.getTop() - ringSize / 2f);
        focusRing.setAlpha(0f);
        focusRing.setScaleX(1.3f);
        focusRing.setScaleY(1.3f);
        focusRing.setVisibility(View.VISIBLE);
        focusRing.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(150)
                .start();

        // Fade out after a delay
        handler.removeCallbacksAndMessages(focusRing);
        handler.postAtTime(() -> focusRing.animate()
                        .alpha(0f)
                        .setDuration(300)
                        .withEndAction(() -> focusRing.setVisibility(View.GONE))
                        .start(),
                focusRing, android.os.SystemClock.uptimeMillis() + 1000);

        // Trigger AF/AE metering on the tapped point
        MeteringPointFactory factory = previewView.getMeteringPointFactory();
        MeteringPoint point = factory.createPoint(x, y);
        FocusMeteringAction action = new FocusMeteringAction.Builder(point)
                .setAutoCancelDuration(3, java.util.concurrent.TimeUnit.SECONDS)
                .build();
        activeCamera.getCameraControl().startFocusAndMetering(action);
    }

    private void animateShutterDown() {
        shutterInner.setBackgroundResource(R.drawable.shutter_button_inner_recording);
        shutterInner.animate().scaleX(0.85f).scaleY(0.85f).setDuration(100).start();
    }

    private void animateShutterUp() {
        shutterInner.animate().scaleX(1f).scaleY(1f).setDuration(100).start();
    }

    private void takePhoto() {
        if (photoCapturePending || imageCapture == null) return;
        photoCapturePending = true;

        // Tell CameraX the real device orientation so it writes correct EXIF
        final int surfaceRotation = switch (currentDeviceOrientation) {
            case 90 -> Surface.ROTATION_270;
            case 180 -> Surface.ROTATION_180;
            case 270 -> Surface.ROTATION_90;
            default -> Surface.ROTATION_0;
        };
        imageCapture.setTargetRotation(surfaceRotation);

        final File photoFile = new File(getCacheDir(), "photo_" + System.currentTimeMillis() + ".jpg");
        final ImageCapture.OutputFileOptions outputOptions =
                new ImageCapture.OutputFileOptions.Builder(photoFile).build();

        imageCapture.takePicture(outputOptions, captureExecutor,
                new ImageCapture.OnImageSavedCallback() {
                    @Override
                    public void onImageSaved(@NonNull ImageCapture.OutputFileResults results) {
                        if (!isBackCamera) {
                            mirrorImage(photoFile);
                        }
                        FileBackend.stripPrivateExif(photoFile);
                        final Uri savedUri = Uri.fromFile(photoFile);
                        runOnUiThread(() -> {
                            photoCapturePending = false;
                            releaseCamera();
                            Intent resultIntent = new Intent();
                            resultIntent.setData(savedUri);
                            resultIntent.putExtra(EXTRA_PHOTO_URI, savedUri.toString());
                            setResult(RESULT_OK, resultIntent);
                            finish();
                        });
                    }

                    @Override
                    public void onError(@NonNull androidx.camera.core.ImageCaptureException e) {
                        Log.e(Config.LOGTAG, "Photo capture failed", e);
                        photoFile.delete();
                        runOnUiThread(() -> {
                            photoCapturePending = false;
                            Toast.makeText(CameraActivity.this,
                                    "Photo capture failed", Toast.LENGTH_SHORT).show();
                        });
                    }
                });
    }

    @SuppressLint("MissingPermission")
    private void startVideoRecording() {
        if (videoCapture == null) {
            Toast.makeText(this, "Video recording not available", Toast.LENGTH_SHORT).show();
            return;
        }

        pendingVideoFile = getVideoFile();
        if (pendingVideoFile == null) return;

        // Tell CameraX the real device orientation so the video has correct rotation metadata
        final int surfaceRotation = switch (currentDeviceOrientation) {
            case 90 -> Surface.ROTATION_270;
            case 180 -> Surface.ROTATION_180;
            case 270 -> Surface.ROTATION_90;
            default -> Surface.ROTATION_0;
        };
        videoCapture.setTargetRotation(surfaceRotation);

        FileOutputOptions fileOutputOptions =
                new FileOutputOptions.Builder(pendingVideoFile).build();

        activeRecording =
                videoCapture
                        .getOutput()
                        .prepareRecording(this, fileOutputOptions)
                        .withAudioEnabled()
                        .asPersistentRecording()
                        .start(
                                ContextCompat.getMainExecutor(this),
                                event -> {
                                    if (event instanceof VideoRecordEvent.Finalize) {
                                        if (recordingCancelled) return;
                                        VideoRecordEvent.Finalize finalize =
                                                (VideoRecordEvent.Finalize) event;
                                        if (!finalize.hasError()) {
                                            Uri videoUri =
                                                    finalize.getOutputResults().getOutputUri();
                                            if (videoUri == null || videoUri == Uri.EMPTY) {
                                                videoUri = Uri.fromFile(pendingVideoFile);
                                            }
                                            releaseCamera();
                                            Intent result = new Intent();
                                            result.setData(videoUri);
                                            result.putExtra(
                                                    EXTRA_VIDEO_URI, videoUri.toString());
                                            result.putExtra(
                                                    EXTRA_FRONT_CAMERA, !isBackCamera);
                                            setResult(RESULT_OK, result);
                                            finish();
                                        } else {
                                            Log.e(
                                                    Config.LOGTAG,
                                                    "Video recording error: "
                                                            + finalize.getError());
                                            Toast.makeText(
                                                            CameraActivity.this,
                                                            "Video recording failed",
                                                            Toast.LENGTH_SHORT)
                                                    .show();
                                            resetRecordingUI();
                                        }
                                    }
                                });

        isRecording = true;
        torchOn = false;
        recordingCancelled = false;
        recordingStartTime = System.currentTimeMillis();
        showRecordingUI();
    }

    private void stopVideoRecording() {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        isRecording = false;
        isLocked = false;
        torchOn = false;
        handler.removeCallbacks(timerRunnable);
        if (activeCamera != null) {
            activeCamera.getCameraControl().enableTorch(false);
        }
        restoreFlashIcon();
        final long elapsed = System.currentTimeMillis() - recordingStartTime;
        if (elapsed < 1000) {
            recordingCancelled = true;
            if (activeRecording != null) {
                activeRecording.stop();
                activeRecording = null;
            }
            resetRecordingUI();
            if (pendingVideoFile != null && pendingVideoFile.exists()) {
                pendingVideoFile.delete();
            }
            Toast.makeText(this, R.string.video_recording_too_short, Toast.LENGTH_SHORT).show();
            return;
        }
        if (activeRecording != null) {
            activeRecording.stop();
            activeRecording = null;
        }
    }

    private void lockRecording() {
        isLocked = true;
        lockIcon.animate().alpha(0f).setDuration(200).withEndAction(() -> {
            lockIcon.setVisibility(View.GONE);
            // Reveal the flip ("rotate") control only AFTER the lock has finished
            // fading out, fading it in, so the two never briefly overlap during
            // the transition. Flipping mid-recording works (the persistent
            // recording survives the camera rebind).
            flipCameraButton.setAlpha(0f);
            flipCameraButton.setVisibility(View.VISIBLE);
            flipCameraButton.animate().alpha(1f).setDuration(150).start();
        }).start();
        shutterOuter.setVisibility(View.VISIBLE);
        shutterOuter.setBackgroundResource(R.drawable.shutter_button_outer);
        shutterInner.setBackgroundResource(R.drawable.shutter_button_recording);
        shutterInner.animate().scaleX(1f).scaleY(1f).setDuration(200).start();
    }

    private void showRecordingUI() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        recordingTimerText.setVisibility(View.VISIBLE);
        lockIcon.setVisibility(View.VISIBLE);
        lockIcon.setAlpha(1f);
        lockIcon.setImageResource(R.drawable.ic_lock_open_outline_24dp);
        // While the slide-to-lock indicator is showing, hide the flip control —
        // it sits where the lock travels and competes with it. It comes back
        // once the recording is locked (see lockRecording).
        flipCameraButton.setVisibility(View.GONE);
        shutterInner.setBackgroundResource(R.drawable.shutter_button_inner_recording);
        // Torch is off at recording start — show flash-off icon
        flashButton.setImageResource(R.drawable.ic_flash_off_24dp);
        handler.post(timerRunnable);
    }

    private void resetRecordingUI() {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        isRecording = false;
        isLocked = false;
        torchOn = false;
        if (activeCamera != null) {
            activeCamera.getCameraControl().enableTorch(false);
        }
        restoreFlashIcon();
        recordingTimerText.setVisibility(View.GONE);
        lockIcon.setVisibility(View.GONE);
        lockIcon.setRotation(currentDisplayRotation);
        lockIcon.setScaleX(1f);
        lockIcon.setScaleY(1f);
        lockIcon.setAlpha(1f);
        lockIcon.setImageResource(R.drawable.ic_lock_open_outline_24dp);
        flipCameraButton.setVisibility(View.VISIBLE);
        shutterOuter.setVisibility(View.VISIBLE);
        shutterOuter.setBackgroundResource(R.drawable.shutter_button_outer);
        shutterInner.setBackgroundResource(R.drawable.shutter_button_inner);
        shutterInner.setScaleX(1f);
        shutterInner.setScaleY(1f);
        recordingTimerText.setText("00:00");
        handler.removeCallbacks(timerRunnable);
    }

    private void toggleFlash() {
        if (isRecording) {
            // During video: toggle torch on/off
            torchOn = !torchOn;
            if (activeCamera != null) {
                activeCamera.getCameraControl().enableTorch(torchOn);
            }
            flashButton.setImageResource(torchOn
                    ? R.drawable.ic_flash_on_24dp
                    : R.drawable.ic_flash_off_24dp);
        } else {
            // Photo mode: cycle off → on → auto
            switch (flashMode) {
                case ImageCapture.FLASH_MODE_OFF:
                    flashMode = ImageCapture.FLASH_MODE_ON;
                    flashButton.setImageResource(R.drawable.ic_flash_on_24dp);
                    // Turn torch on immediately as a viewfinder light
                    if (activeCamera != null) {
                        activeCamera.getCameraControl().enableTorch(true);
                    }
                    break;
                case ImageCapture.FLASH_MODE_ON:
                    flashMode = ImageCapture.FLASH_MODE_AUTO;
                    flashButton.setImageResource(R.drawable.ic_flash_auto_24dp);
                    // Auto mode — turn torch off, flash fires only on capture
                    if (activeCamera != null) {
                        activeCamera.getCameraControl().enableTorch(false);
                    }
                    break;
                case ImageCapture.FLASH_MODE_AUTO:
                default:
                    flashMode = ImageCapture.FLASH_MODE_OFF;
                    flashButton.setImageResource(R.drawable.ic_flash_off_24dp);
                    if (activeCamera != null) {
                        activeCamera.getCameraControl().enableTorch(false);
                    }
                    break;
            }
            if (imageCapture != null) {
                imageCapture.setFlashMode(flashMode);
            }
        }
    }

    private void updateFlashVisibility() {
        flashButton.setVisibility(isBackCamera ? View.VISIBLE : View.GONE);
    }

    private void restoreFlashIcon() {
        switch (flashMode) {
            case ImageCapture.FLASH_MODE_ON:
                flashButton.setImageResource(R.drawable.ic_flash_on_24dp);
                break;
            case ImageCapture.FLASH_MODE_AUTO:
                flashButton.setImageResource(R.drawable.ic_flash_auto_24dp);
                break;
            case ImageCapture.FLASH_MODE_OFF:
            default:
                flashButton.setImageResource(R.drawable.ic_flash_off_24dp);
                break;
        }
    }

    private void flipCamera() {
        // Turn off torch before flipping
        if (activeCamera != null) {
            activeCamera.getCameraControl().enableTorch(false);
        }
        isBackCamera = !isBackCamera;
        ListenableFuture<ProcessCameraProvider> cameraProviderFuture =
                ProcessCameraProvider.getInstance(this);
        cameraProviderFuture.addListener(
                () -> {
                    try {
                        ProcessCameraProvider provider = cameraProviderFuture.get();
                        bindCameraUseCases(provider);
                        updateFlashVisibility();
                        // Re-enable torch if flash is on after rebinding
                        if (isBackCamera && activeCamera != null && flashMode == ImageCapture.FLASH_MODE_ON) {
                            activeCamera.getCameraControl().enableTorch(true);
                        }
                    } catch (ExecutionException | InterruptedException e) {
                        Log.e(Config.LOGTAG, "Camera flip failed", e);
                    }
                },
                ContextCompat.getMainExecutor(this));
    }

    private Uri getPhotoUri() {
        try {
            final String filename =
                    String.format(
                            "IMG_%s.jpg",
                            new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                                    .format(new java.util.Date()));
            final File directory = getCameraDirectory();
            final File file = new File(directory, filename);
            return Uri.fromFile(file);
        } catch (Exception e) {
            Log.e(Config.LOGTAG, "Failed to create photo URI", e);
            return null;
        }
    }

    private File getVideoFile() {
        try {
            final String filename =
                    String.format(
                            "VID_%s.mp4",
                            new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                                    .format(new java.util.Date()));
            final File directory = getCameraDirectory();
            return new File(directory, filename);
        } catch (Exception e) {
            Log.e(Config.LOGTAG, "Failed to create video file", e);
            return null;
        }
    }

    private File getCameraDirectory() {
        final File directory =
                new File(
                        android.os.Environment.getExternalStoragePublicDirectory(
                                android.os.Environment.DIRECTORY_DCIM),
                        "Camera");
        if (!directory.exists()) {
            directory.mkdirs();
        }
        return directory;
    }

    private void mirrorImage(final File file) {
        try {
            // Read EXIF rotation first
            final androidx.exifinterface.media.ExifInterface exif =
                    new androidx.exifinterface.media.ExifInterface(file.getAbsolutePath());
            final int orientation = exif.getAttributeInt(
                    androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                    androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL);
            int rotation = 0;
            switch (orientation) {
                case androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90: rotation = 90; break;
                case androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180: rotation = 180; break;
                case androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270: rotation = 270; break;
            }
            // Decode, apply rotation + horizontal flip as pixel data
            Bitmap bitmap = android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath());
            if (bitmap == null) return;
            final android.graphics.Matrix matrix = new android.graphics.Matrix();
            if (rotation != 0) matrix.postRotate(rotation);
            matrix.postScale(-1, 1, bitmap.getWidth() / 2f, bitmap.getHeight() / 2f);
            final Bitmap mirrored = Bitmap.createBitmap(bitmap, 0, 0,
                    bitmap.getWidth(), bitmap.getHeight(), matrix, true);
            bitmap.recycle();
            // Save without EXIF orientation (pixels are already correct)
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(file)) {
                mirrored.compress(Bitmap.CompressFormat.JPEG, 92, fos);
            }
            mirrored.recycle();
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "Failed to mirror front camera image", e);
        }
    }


    private File getFileFromUri(Uri uri) {
        if (uri == null) return null;
        final String path = uri.getPath();
        if (path == null) return null;
        final File file = new File(path);
        final File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        return file;
    }

    /**
     * Hardware-keyboard shortcuts. Space/Enter takes a photo (or stops an
     * in-progress recording); {@code v} toggles video recording start/stop;
     * {@code f} flash, {@code r} flip, {@code x} close. Arrow keys are swallowed
     * so they never move focus / paint a highlight on a control.
     */
    @Override
    public boolean dispatchKeyEvent(final KeyEvent event) {
        final int keyCode = event.getKeyCode();
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return true; // never highlight a control
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_SPACE:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_C: // 'c' takes a photo, like Space
                    if (isRecording) {
                        stopVideoRecording();
                    } else {
                        takePhoto();
                    }
                    return true;
                case KeyEvent.KEYCODE_V:
                    if (isRecording) {
                        stopVideoRecording();
                    } else if (!photoCapturePending && videoCapture != null) {
                        startVideoRecording();
                        lockRecording();
                    }
                    return true;
                case KeyEvent.KEYCODE_F:
                    if (flashButton.getVisibility() == View.VISIBLE) {
                        flashButton.performClick();
                    }
                    return true;
                case KeyEvent.KEYCODE_R:
                    // Flip works whether idle or recording.
                    if (flipCameraButton.getVisibility() == View.VISIBLE) {
                        flipCameraButton.performClick();
                    }
                    return true;
                case KeyEvent.KEYCODE_X:
                    findViewById(R.id.close_button).performClick();
                    return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (isRecording) {
            recordingCancelled = true;
            if (activeRecording != null) {
                activeRecording.stop();
                activeRecording = null;
            }
            isRecording = false;
            resetRecordingUI();
            // Delete the cancelled video file
            if (pendingVideoFile != null && pendingVideoFile.exists()) {
                pendingVideoFile.delete();
            }
        } else {
            setResult(RESULT_CANCELED);
            final Intent upIntent = new Intent(this, ConversationsActivity.class);
            upIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(upIntent);
            finish();
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        captureExecutor.shutdownNow();
        if (orientationListener != null) {
            orientationListener.disable();
        }
        super.onDestroy();
    }

    /**
     * Release the bound camera as soon as a capture is committed so
     * Android's privacy chip can transition from the "in use" chip down
     * to the small dot without waiting for the activity to finish/destroy.
     */
    private void releaseCamera() {
        if (cameraProvider != null) {
            try {
                cameraProvider.unbindAll();
            } catch (final Exception ignored) {
            }
            cameraProvider = null;
        }
    }
}
