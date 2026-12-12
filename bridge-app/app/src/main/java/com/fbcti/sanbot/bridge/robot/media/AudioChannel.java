/**
 * @file        AudioChannel.java
 * @brief       Implements AudioChannel class.
 */
package com.fbcti.sanbot.bridge.robot.media;

import android.media.AudioManager;
import android.support.annotation.Nullable;

import com.fbcti.sanbot.bridge.util.StringUtils;

/**
 * Enumerates supported audio channels.
 *
 * The supported audio channels include a subset of the Android audio streams plus the custom
 * microphone channel. Channels are identified by an id and a type. For Android audio streams the
 * channel id is equal to the Android @c AudioManager stream id.
 *
 * @version     1.1.001
 * @date        10 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.1.001
 * @changelog
 */
public enum AudioChannel
{
    NONE(0, null),
    SYSTEM(AudioManager.STREAM_SYSTEM, "system"),
    MUSIC(AudioManager.STREAM_MUSIC, "music"),
    ALARM(AudioManager.STREAM_ALARM, "alarm"),
    NOTIFICATION(AudioManager.STREAM_NOTIFICATION, "notification"),
    TTS(9, "tts"),
    MIC(10, "mic");

    /** Audio channel id. */
    private int id;

    /** Audio channel type. */
    private String type;

    //region *** CONSTRUCTORS ***

    /**
     * Creates enumerator value matching the specified id and type.
     *
     * @param   id              audio channel id
     * @param   type            audio channel type
     */
    AudioChannel(int id, String type)
    {
        this.id = id;
        this.type = type;
    }

    //endregion

    //region PUBLIC METHODS ***

    /**
     * Returns the audio channel id matching the enumerator value.
     *
     * @return  audio channel id matching enumerator value
     */
    public int id()
    {
        return id;
    }

    /**
     * Returns the audio channel type matching the enumerator value.
     *
     * @return  audio channel type matching enumerator value
     */
    public String type()
    {
        return type;
    }

    /**
     * Returns the enumerator value matching the specified audio channel id.
     *
     * @param   id              audio channel id
     *
     * @return  AudioChannel enumerator value matching audio channel id
     *
     * If there is no enumerator value matching the specified id the method returns @c null.
     */
    @Nullable
    public static AudioChannel fromId(int id)
    {
        for (AudioChannel channel : values())
        {
            if (id == channel.id) return channel;
        }
        return null;
    }

    /**
     * Returns a string representation of the enumerator value.
     *
     * @return  string representation of the enumerator value
     */
    @Override
    public String toString()
    {
        return type;
    }

    /**
     * Returns the enumerator value matching the specified audio channel type.
     *
     * @param   type            audio channel type
     *
     * @return  AudioChannel enumerator value matching audio channel type
     *
     * If @c type is @c null or blank the @c NONE value is returned. If there is no enumerator value
     * matching the specified type the method returns @c null.
     */
    @Nullable
    public static AudioChannel fromType(String type)
    {
        if (StringUtils.isBlank(type)) return NONE;

        type = type.trim();
        for (AudioChannel channel : values())
        {
            if (type.equalsIgnoreCase(channel.type)) return channel;
        }
        return null;
    }

    //endregion
}
