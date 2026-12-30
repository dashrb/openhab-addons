/**
 * Copyright (c) 2010-2023 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.blink.internal.dto;

import java.time.OffsetDateTime;
import java.util.List;

import org.openhab.binding.blink.internal.config.CameraConfiguration;

/**
 * The {@link BlinkEvents} class is the DTO for the video events api call, wrapping items showed in the new media list,
 * also being used to watch for motion.
 *
 * @author Sascha Volkenandt - Initial contribution
 * @author Robert T. Brown (-rb) - support Blink Authentication changes in 2025 (OAUTHv2)
 * @author Volker Bier - add support for Doorbells
 */
public class BlinkEvents {

    public long pagination_key;
    public List<Media> media;

    public static class Media {

        public long id;
        public OffsetDateTime created_at;
        public OffsetDateTime updated_at;
        public boolean deleted;
        public boolean watched;
        public String thumbnail;
        public String media;
        public String device;
        public long device_id;
        public long network_id;
        public int clip_length; // in seconds, e.g. 60
        public String clip_start_millis; // in ISO8601 with msec, e.g. "2026-12-28T22:39:41.000Z"
        public long ring_device_id; // what are these nefarious bastards doing with our video clips?
        public boolean is_new_event = true; // not in JSON, we set this to false when loading historical events

        public boolean isDeletedEvent() {
            return deleted;
        }

        public boolean isUpdatedEvent() {
            if ((created_at == null) || (updated_at == null)) {
                return false;
            }
            return !created_at.isEqual(updated_at); // blink updates the field "updated_at" when you watch the clip
        }

        public boolean isNewEvent() {
            return (is_new_event) && (!isDeletedEvent() && !isUpdatedEvent());
        }

        public boolean isCamera() {
            return true;
            /*-
             * Was:
             * return "catalina".equals(device);
             *
             * But I have observed these device type names:
             *
             * Device       Common Name
             * ~~~~~~       ~~~~~~~~~~~
             * camera       XT and XT2 cameras (the 2 original generations)
             * catalina     gen3
             * sedona       gen4
             * lotus        doorbell
             * owl          mini
             *
             * These are all cameras, so I'm hardcoding "true" here until someone identifies a media event NOT generated
             * by a camera.
             **/
        }

        public boolean isForThisCamera(CameraConfiguration config) {
            return isCamera() && network_id == config.networkId && device_id == config.cameraId;
        }

        @Override
        public String toString() {
            return ("NetworkId/DeviceId/MediaId: " + network_id + "/" + device_id + "/" + id + ", Device: " + device
                    + ", thumbnail: " + thumbnail + ", Watched=" + watched + ", Deleted?=" + deleted + ", Created at: "
                    + created_at + ", Updated at: " + updated_at);
        }
    }

    /*-
     *  from /api/v4/accounts/121212/media?start_time=2026-11-13T06:25:50Z
     *       contains pagination_key needed to loop!
     *       also contains the media[] which is what populates BlinkEvents instances
    
    {
    "pagination_key": 7720173117886111111,
    "page_size": 200,
    "media": [
    {
      "id": 772449344696451111111,
      "created_at": "2026-12-28T22:39:41+00:00",
      "updated_at": null,
      "deleted": false,
      "device": "catalina",
      "device_id": 12341234,
      "device_name": "MyCameraNameHere",
      "network_id": 123123,
      "network_name": "MySyncModuleNetworkNameHere",
      "type": "video",
      "source": "snapshot",
      "watched": false,
      "is_favorite": null,
      "partial": false,
      "thumbnail": "https://rest-u008.immedia-semi.com/api/v4/accounts/123/media/EVM-34563456-34563456-12341234-catalina-123123-snapshot-772449344696451111111/thumbnail/contents",
      "media": "https://rest-u008.immedia-semi.com/api/v4/accounts/123/media/EVM-34563456-34563456-12341234-catalina-123123-snapshot-772449344696451111111/video/contents",
      "event_type": "snapshot",
      "cv_detection": [],
      "no_media_reason": null,
      "metadata": "{\"pts_length_ms\":16000}",
      "additional_devices": [],
      "time_zone": "America/New_York",
      "clip_length": 16,
      "clip_length_ms": 16000,
      "clip_start_millis": "2026-12-28T22:39:41.000Z",
      "primary_id": null,
      "secondary_id": null,
      "ai_vd": null,
      "unusual_activity": null,
      "similarity_group_id": null,
      "profiles": null,
      "ring_device_id": 98769876
    },
    {
      "id": 7724465641346222222,
      "created_at": "2026-12-28T21:01:47+00:00",
      "updated_at": null,
      "deleted": false,
      "device": "lotus",
      "device_id": 1234512345,
      "device_name": "Doorbell",
      "network_id": 123123,
      "network_name": "MySyncModuleNetworkNameHere",
      "type": "video",
      "source": "snapshot",
      "watched": false,
      "is_favorite": null,
      "partial": false,
      "thumbnail": "https://rest-u008.immedia-semi.com/api/v4/accounts/123/media/EVM-34563456-34563456-1234512345-lotus-123123-snapshot-7724465641346222222/thumbnail/contents",
      "media": "https://rest-u008.immedia-semi.com/api/v4/accounts/123/media/EVM-34563456-34563456-1234512345-lotus-123123-snapshot-7724465641346222222/video/contents",
      "event_type": "snapshot",
      "cv_detection": [],
      "no_media_reason": null,
      "metadata": "{\"pts_length_ms\":27000}",
      "additional_devices": [],
      "time_zone": "America/New_York",
      "clip_length": 27,
      "clip_length_ms": 27000,
      "clip_start_millis": "2026-12-28T21:01:47.000Z",
      "primary_id": null,
      "secondary_id": null,
      "ai_vd": null,
      "unusual_activity": null,
      "similarity_group_id": null,
      "profiles": null,
      "ring_device_id": 98765555
    },
    {
      "id": 7724426381074333333,
      "created_at": "2026-12-28T18:29:13+00:00",
      "updated_at": null,
      "deleted": false,
      "device": "sedona",
      "device_id": 12345666,
      "device_name": "Sidewalk",
      "network_id": 123123,
      "network_name": "MySyncModuleNetworkNameHere",
      "type": "video",
      "source": "pir",
      "watched": true,
      "is_favorite": null,
      "partial": false,
      "thumbnail": "https://rest-u008.immedia-semi.com/api/v4/accounts/121212/media/EVM-34563456-34563456-12345666-sedona-123123-pir-7724426381074333333/thumbnail/contents",
      "media": "https://rest-u008.immedia-semi.com/api/v4/accounts/121212/media/EVM-34563456-34563456-12345666-sedona-123123-pir-7724426381074333333/video/contents",
      "event_type": "pir",
      "cv_detection": [],
      "no_media_reason": null,
      "metadata": "{\"pts_length_ms\":21163}",
      "additional_devices": [],
      "time_zone": "America/New_York",
      "clip_length": 21,
      "clip_length_ms": 21163,
      "clip_start_millis": "2026-12-28T18:29:13.927Z",
      "primary_id": null,
      "secondary_id": null,
      "ai_vd": null,
      "unusual_activity": null,
      "similarity_group_id": null,
      "profiles": null,
      "ring_device_id": 98764444
    },
     */
}
