package app.slash.mobile.assistant;

import android.service.voice.VoiceInteractionService;

/**
 * Digital-assistant registration. Users pick OpenSlash as the default
 * assistant in Android Settings (guided setup page); the system then
 * invokes AssistantSessionService via the assistant gesture where the
 * device/OEM supports it. No gesture interception is faked here.
 */
public final class AssistantVoiceService extends VoiceInteractionService {
}
