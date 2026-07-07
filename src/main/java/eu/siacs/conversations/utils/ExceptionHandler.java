package eu.siacs.conversations.utils;

import android.content.Context;

import androidx.annotation.NonNull;

import eu.siacs.conversations.services.NotificationService;

import java.lang.Thread.UncaughtExceptionHandler;

public class ExceptionHandler implements UncaughtExceptionHandler {

    private final UncaughtExceptionHandler defaultHandler;
    private final Context context;

    ExceptionHandler(final Context context) {
        this.context = context;
        this.defaultHandler = Thread.getDefaultUncaughtExceptionHandler();
    }

    @Override
    public void uncaughtException(@NonNull Thread thread, final Throwable throwable) {
        NotificationService.cancelIncomingCallNotification(context);
        this.defaultHandler.uncaughtException(thread, throwable);
    }
}
