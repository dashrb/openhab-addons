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
package org.openhab.binding.blink.internal.handler;

import static org.openhab.binding.blink.internal.BlinkBindingConstants.PROPERTY_HARDWARE_ID;

import java.io.IOException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.blink.internal.MediaManager;
import org.openhab.binding.blink.internal.config.AccountConfiguration;
import org.openhab.binding.blink.internal.config.CameraConfiguration;
import org.openhab.binding.blink.internal.discovery.BlinkDiscoveryService;
import org.openhab.binding.blink.internal.dto.BlinkAccount;
import org.openhab.binding.blink.internal.dto.BlinkCamera;
import org.openhab.binding.blink.internal.dto.BlinkEvents;
import org.openhab.binding.blink.internal.dto.BlinkHomescreen;
import org.openhab.binding.blink.internal.dto.BlinkNetwork;
import org.openhab.binding.blink.internal.dto.BlinkSyncModule;
import org.openhab.binding.blink.internal.service.AccountService;
import org.openhab.binding.blink.internal.servlet.MediaServlet;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.io.net.http.HttpClientFactory;
import org.openhab.core.net.NetworkAddressService;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseBridgeHandler;
import org.openhab.core.thing.binding.ThingHandlerService;
import org.openhab.core.types.Command;
import org.ops4j.pax.web.service.http.HttpService;
import org.osgi.framework.BundleContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;

/**
 * The {@link AccountHandler} is responsible for initializing the blink account which is used as a bridge
 * for the blink things camera and network.
 *
 * It also provides the methods for updating camera and network states.
 *
 * @author Matthias Oesterheld - Initial contribution
 * @author Robert T. Brown (-rb) - support Blink Authentication changes in 2025 (OAUTHv2)
 * @author Volker Bier - add support for Doorbells
 */
@NonNullByDefault
public class AccountHandler extends BaseBridgeHandler {

    private static final OffsetDateTime EPOCH_UTC = Instant.EPOCH.atOffset(ZoneOffset.UTC);
    private final Logger logger = LoggerFactory.getLogger(AccountHandler.class);
    BundleContext bundleContext;

    @NonNullByDefault({})
    AccountConfiguration config;
    AccountService blinkService;
    private final HttpService httpService;
    private final NetworkAddressService networkAddressService;
    Storage<String> storage;
    @Nullable
    BlinkAccount blinkAccount;
    @Nullable
    BlinkHomescreen cachedHomescreen;
    OffsetDateTime eventSince = EPOCH_UTC;
    @Nullable
    ScheduledFuture<?> refreshStateJob;
    private final Object refreshStateMonitor = new Object();
    private int consecutiveRefreshFailures = 0;
    private Gson gson;
    private static int MAX_FAILURES_BEFORE_OFFLINE = 5;
    private static String STORAGE_KEY_BLINKACCOUNT = "BlinkAccount";
    MediaManager mediaManager = new MediaManager(this, scheduler);
    @Nullable
    MediaServlet mediaServlet;

    public AccountHandler(Bridge bridge, BundleContext bundleContext, HttpService httpService,
            NetworkAddressService networkAddressService, StorageService storageService,
            HttpClientFactory httpClientFactory, Gson gson) {
        super(bridge);
        this.bundleContext = bundleContext;
        logger.info("Welcome to the Blink Binding, version {}", bundleContext.getBundle().getVersion());
        updateProperty("Blink Binding Version", bundleContext.getBundle().getVersion().toString());

        this.gson = gson;
        String uuid = this.getThing().getUID().getAsString();
        uuid = uuid.replace(':', '_'); // The filesystem storage service converts ":" to "%3A", I prefer a clean "_"
        String storageName = "org.openhab.binding.blink." + uuid;
        this.storage = storageService.getStorage(storageName, String.class.getClassLoader());
        this.blinkService = new AccountService(httpClientFactory.getCommonHttpClient(), storage, gson);
        this.httpService = httpService;
        this.networkAddressService = networkAddressService;
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
    }

    @Override
    public Collection<Class<? extends ThingHandlerService>> getServices() {
        return Collections.singleton(BlinkDiscoveryService.class);
    }

    @Override
    public void initialize() {
        AccountConfiguration newConfig = getConfigAs(AccountConfiguration.class);
        final boolean userEmailUpdated;
        String explanation = "Wait for login";
        if (config != null && !config.email.equals(newConfig.email)) {
            // the user modified the BlinkAccount Configuration to change their email address.
            // In this situation we do not want to continue to use old tokens, particularly if
            // they are trying to SWITCH to a different blink account. Force a full login.
            logger.warn("User's email address has changed, must perform full login (was {}, now {})", config.email,
                    newConfig.email);
            userEmailUpdated = true;
            explanation = "Wait for login (email address changed!)";
        } else {
            userEmailUpdated = false;
        }
        config = getConfigAs(AccountConfiguration.class);

        if (mediaServlet == null) {
            try {
                logger.trace("Registering media servlet");
                mediaServlet = new MediaServlet(httpService, this);
            } catch (IllegalStateException e) {
                logger.warn("Failed to create media servlet", e);
            }
        }

        String scheme = "http://";
        int port = 8080;
        String env = System.getenv("OPENHAB_HTTP_PORT");
        if (env != null) {
            try {
                // make sure it's a legitimate integer port number
                port = Integer.parseInt(env);
            } catch (NumberFormatException e) {
                // no need to do anything, we will use the fallback/default port 8080
            }
        }
        String url = scheme + networkAddressService.getPrimaryIpv4HostAddress() + ":" + port + "/blink/account/"
                + thing.getUID().getId() + "/media";
        updateProperty("Recorded Videos", url);

        // set the thing status to UNKNOWN temporarily and let the background task decide for the real status.
        updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_PENDING, explanation);

        scheduler.execute(() -> {
            initializeBlinkAuthentication(userEmailUpdated);
        });
    }

    void initializeBlinkAuthentication(final boolean userEmailUpdated) {
        // get (or generate for new bridges) the blink hardware id.
        // hardwareId is stored in Storage, but also in Properties in case Storage is lost.
        Map<String, String> properties = editProperties();
        String hardwareId = properties.get(PROPERTY_HARDWARE_ID);
        if (!userEmailUpdated) {
            // must not resume via tokens if user modifies their email address (blink account)
            boolean fullyAuthenticated = resumeSessionFromTokens();
            if (fullyAuthenticated) {
                return;
            }
        }
        // If the hardwareId from Storage is different from the one in Properties, use Storage.
        // Why? because it's tied to the tokens. However, Storage isn't saved until a successful
        // login, including MFA. Until that time, we need to retain the HardwareId. Also, if the
        // user creates a new blink Account but wants to copy the Storage to the new account
        // (e.g. migration to a new machine?), then honor the one from Storage.
        BlinkAccount localAccount = blinkAccount;
        if (localAccount != null) {
            if (!localAccount.account.hardware_id.equals(hardwareId)) {
                hardwareId = localAccount.account.hardware_id;
                updateProperty(PROPERTY_HARDWARE_ID, hardwareId);
            }
        }
        // remove old Properties used by openhab blink binding v4.1.
        // need to call updateProperty() one at a time in order to erase them.
        updateProperty("lastTokenRefresh", null);
        updateProperty("clientId", null);
        updateProperty("token", null);
        updateProperty("generatedClientId", null);
        updateProperty("validationUrl", null);

        // unable to find or use any previous authentication tokens.
        // Determine if we are at stage 1 (ready to send user/pass) or stage 2 (user typed in the MFA code)
        boolean needLoginStage1 = false;
        if ((config.mfaCode == null) || config.mfaCode.isBlank() || (hardwareId == null) || hardwareId.isBlank()) {
            needLoginStage1 = true;
            logger.trace("Initial Login required to initialize OAUTH parameters. Existing parameters:");
            logger.trace("  MFA Code = {}", config.mfaCode);
            logger.trace("  Hardware Id = {}", hardwareId);
            // The hardware_id needs to stay consistent across OAUTH flow.
            // Hopefully we loaded one from Storage from a previous successful authentication.
            // If not, hopefully we retrieved it from Properties, from a previous (failed) authentication.
            // If not, we need to make a fresh one, save it in Properties, use it in authentication, and
            // ultimately save it in Storage after successful authentication.
            if ((hardwareId == null) || (hardwareId.isBlank())) {
                hardwareId = UUID.randomUUID().toString().toUpperCase();
                updateProperty(PROPERTY_HARDWARE_ID, hardwareId);
            }
        }
        String potentialCause = "username and password";
        try {
            if (needLoginStage1) {
                logger.debug("Logging into Blink Servers using OAUTH. Our hardware id is {}", hardwareId);
                blinkService.loginStage1WithUsername(config, hardwareId);
                logger.debug("Successfully sent username & password. Now waiting for MFA Code");
                updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_PENDING,
                        "Waiting for MFA Code. Enter the MFA Code you received via SMS or email, then Save");
            } else {
                logger.debug("Submitting MFA Code to Blink Servers to complete authentication process");
                potentialCause = "MFA code";
                blinkAccount = blinkService.loginStage2WithMfa(config, hardwareId);
                Configuration updatedConfig = editConfiguration();
                updatedConfig.put("mfaCode", ""); // MFA can only be used one time, and we did, so clear it now
                updateConfiguration(updatedConfig);
                setOnline();
                storeBlinkAccount(blinkAccount);
            }
        } catch (Exception e) {
            logger.error("Error connecting to Blink servers with given credentials. Check {}", potentialCause, e);
            // After a failure, discard the MFA code so as to start the process over again
            Configuration updatedConfig = editConfiguration();
            updatedConfig.put("mfaCode", "");
            updateConfiguration(updatedConfig);
            // Have observed that during an authentication failure, Blink is sending back an HTTP status
            // indicating a Challenge failure, but they are not sending a WWW-Authentication header
            // as required by the HTTP protocol. Because of this, the openhab framework's built-in
            // jetty client throws an exception which says:
            // "HTTP protocol violation: Authentication challenge without WWW-Authenticate header"
            // And this is totally Blink's fault, and of no value to the openhab user. So I'm going
            // to send a more user-friendly explanation in the Offline details.
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                    "Credentials were not accepted by Blink. Verify the " + potentialCause);
        }
    }

    /**
     * When blinkAccount is null, we can attempt to load the BlinkAccount from Storage, which
     * may include usable authentication tokens. This is useful at a bootup, as well as during
     * operations if the Blink Servers are unavailable for a period of time, forcing us OFFLINE.
     *
     * This method modifies the instance variable this.blinkAccount.
     *
     * If it fails to load anything, then this.blinkAccount will remain null.
     * However, if it is able to load information from Storage, then the contents of this.blinkAccount
     * with either be:
     *
     * (A: if we are fully authenticated to commercial Blink servers), this.blinkAccount will
     * be complete, including authentication tokens,
     *
     * OR
     *
     * (B: if Storage contained the user's account information, but the Blink servers rejected the auth tokens)
     * this.blinkAccount will be partially populated, meaning that this.blinkAccount.account has our previously
     * stored information, but this.blinkAccount.auth contains only null fields.)
     *
     * @return boolean indicating if we are fully authenticated. If false, then the caller should initiate the
     *         stage1 login flow, providing the username and password, and wait for the user to receive an MFA code.
     *
     */
    private boolean resumeSessionFromTokens() {
        BlinkAccount localAccount = blinkAccount;
        if ((localAccount == null) || (localAccount.auth.refresh_token == null)) {
            // we don't have any tokens in memory. Load from storage to see if there are any there.
            String blinkAccountJson = storage.get(STORAGE_KEY_BLINKACCOUNT);
            if (blinkAccountJson != null) {
                // See if we can refresh the authentication token from the previous execution
                BlinkAccount storedBlinkAccount = gson.fromJson(blinkAccountJson, BlinkAccount.class);
                if (storedBlinkAccount == null) {
                    logger.debug("BlinkAccount information from persistent storage appears to be corrupt: {}",
                            storedBlinkAccount);
                    return false;
                }
                logger.debug("Inspecting BlinkAccount information from persistent storage: {}", storedBlinkAccount);
                if (storedBlinkAccount.auth == null || storedBlinkAccount.auth.refresh_token == null
                        || storedBlinkAccount.auth.refresh_token.isBlank()) {
                    logger.debug("Stored BlinkAccount does not contain any tokens");
                    return false;
                }
                blinkAccount = new BlinkAccount(storedBlinkAccount);
            }

        }
        if (blinkAccount == null) {
            // no account in memory, and no account in JSON (maybe we just upgraded from openhab v4.1?)
            // in any case, we can't resume a session, so return false to initiate the complete login flow.
            logger.debug("Unable to resumeSessionFromTokens: no account in memory, and none in JSON. Need fresh login");
            return false;
        }
        // at this point, we have a populated BlinkAccount, either from memory, or from Storage. Try it!
        try {
            boolean tokenValid = blinkService.verifyAuthentication(blinkAccount);
            if (!tokenValid) {
                blinkAccount = blinkService.refreshToken(blinkAccount);
            }
            setOnline();
            storeBlinkAccount(blinkAccount);
            return true;
        } catch (IOException e) {
            logger.info("Unable to refresh existing authentication token (fresh login may be required)");
        }

        return false;
    }

    void storeBlinkAccount(@Nullable BlinkAccount account) {
        if (account == null || account.auth == null || account.account == null) {
            throw new IllegalArgumentException("This Blink Account is not authenticated yet");
        }
        Map<String, String> newProps = editProperties();
        newProps = account.toAccountProperties();
        updateProperties(newProps);
        String accountJson = gson.toJson(account);
        storage.put(STORAGE_KEY_BLINKACCOUNT, accountJson);
    }

    @Override
    public void dispose() {
        logger.debug("Disposing account handler");
        blinkService.dispose();
        cleanup();
        super.dispose();
    }

    void cleanup() {
        synchronized (refreshStateMonitor) {
            if (refreshStateJob != null) {
                refreshStateJob.cancel(true);
                refreshStateJob = null;
            }
        }

        MediaServlet media = this.mediaServlet;
        if (media != null) {
            logger.debug("Disposing Media servlet");
            media.dispose();
        }
        this.mediaServlet = null;

        this.mediaManager.cleanup();

        logger.debug("cleanup {}", getThing().getUID().getAsString());
    }

    public void setOnline() {
        logger.debug("Setting blink account bridge online");
        boolean scheduleAutoRefresh;
        synchronized (refreshStateMonitor) {
            scheduleAutoRefresh = (refreshStateJob == null);
        }
        refreshState(scheduleAutoRefresh);
        updateStatus(ThingStatus.ONLINE);
    }

    public void setOffline(Throwable cause) {
        setOffline(cause.getMessage());
    }

    public void setOffline(@Nullable String reason) {
        logger.error("Blink Account is going offline after communication error: {}", reason);
        blinkAccount = null;
        updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, reason);
    }

    boolean ensureAccessTokenIsValid() {
        BlinkAccount localAccount = blinkAccount;
        if (localAccount == null || localAccount.auth == null) {
            // If we had been ONLINE, but went OFFLINE due to network issues, we would arrive here
            // with blinkAccount being null, but perfectly resumable using the tokens in Storage
            // (once the network connectivity is restored, of course). So try that first.
            if (!resumeSessionFromTokens()) {
                logger.debug("Not currently able to connect to the commercial Blink Servers");
                return false;
            }
            localAccount = blinkAccount;
        }
        if ((localAccount == null) || (localAccount.auth == null)) {
            // We shouldn't get into this block but the extra null check is for the compiler warning.
            logger.debug("Not currently able to connect to the commercial Blink Servers to resume session");
            return false;
        }
        boolean refreshTokenNow = ((localAccount.auth.tokenExpiresAt == null)
                || Instant.now().isAfter(localAccount.auth.tokenExpiresAt));
        if (!refreshTokenNow) {
            // The token does not expire yet. We are good to go!
            return true;
        }
        // The access_token is expiring. Use the refresh_token to refresh it.
        try {
            logger.debug("Refreshing blink authentication token (it expired at {})", localAccount.auth.tokenExpiresAt);
            blinkAccount = blinkService.refreshToken(blinkAccount);
            updateStatus(ThingStatus.ONLINE);
            storeBlinkAccount(blinkAccount);
            return true;
        } catch (IOException e) {
            logger.error("Could not refresh blink authentication token", e);
            // the java exception is logged, let's use something slightly more user friendly for the UI
            setOffline("Unable to refresh the authentication token. Re-Enable to login using a new MFA code.");
            return false;
        }
    }

    /**
     * Perform a homescreen update, either because refreshInterval has elapsed or due to an event.
     *
     * @param autoScheduleMore true if refreshInterval has elapsed, otherwise false
     */
    void refreshState(boolean autoScheduleMore) {
        synchronized (refreshStateMonitor) {
            try {
                if (ensureAccessTokenIsValid()) {
                    loadDevices();
                    loadEvents();
                    consecutiveRefreshFailures = 0;
                    updateStatus(ThingStatus.ONLINE);
                }
            } catch (IOException e) {
                consecutiveRefreshFailures++;
                logger.warn("Communication error ({}/{}) while refreshing devices: Error: {}",
                        consecutiveRefreshFailures, MAX_FAILURES_BEFORE_OFFLINE, e.getMessage());
                if (consecutiveRefreshFailures >= MAX_FAILURES_BEFORE_OFFLINE) {
                    setOffline("Unable to connect to commercial Blink Servers");
                    consecutiveRefreshFailures = 0;
                } else {
                    if (getThing().getStatus() == ThingStatus.ONLINE) {
                        // We are "online" but our periodic refresh task has failed to connect.
                        // Could be a transient sort of error, but let's reflect the condition.
                        updateStatus(ThingStatus.ONLINE, ThingStatusDetail.NONE, "Transient Communication Error ("
                                + consecutiveRefreshFailures + "/" + MAX_FAILURES_BEFORE_OFFLINE + "). Retrying...");
                    }
                }
            } finally {
                if (autoScheduleMore) {
                    config = getConfigAs(AccountConfiguration.class);
                    logger.trace("Handler ({}) is scheduling another refresh in {} seconds", this.hashCode(),
                            config.refreshInterval);
                    refreshStateJob = scheduler.schedule(() -> refreshState(true), config.refreshInterval,
                            TimeUnit.SECONDS);
                }
            }
        }
    }

    public @Nullable BlinkHomescreen getDevices(boolean refresh) {
        if (refresh || cachedHomescreen == null) {
            refreshState(false);
        }
        return cachedHomescreen;
    }

    void loadDevices() throws IOException {
        logger.debug("Loading devices from Blink API");
        cachedHomescreen = blinkService.getDevices(blinkAccount);
        mediaManager.updateCameraList(cachedHomescreen);
        fireHomescreenUpdate();
    }

    void loadEvents() throws IOException {
        logger.debug("Loading events from Blink API since {}", eventSince);
        BlinkEvents events = blinkService.getEvents(blinkAccount, eventSince);
        logger.debug("Total number of events loaded: " + events.media.size());
        OffsetDateTime nextEventSince = eventSince;
        for (BlinkEvents.Media mediaEvent : events.media) {
            if (mediaEvent.deleted) {
                mediaManager.removeEvent(mediaEvent.id);
            } else {
                mediaManager.addEvent(mediaEvent.id, mediaEvent);
            }
            if (mediaEvent.updated_at != null) {
                if (nextEventSince.isBefore(mediaEvent.updated_at)) {
                    nextEventSince = mediaEvent.updated_at.plusSeconds(1);
                }

            } else {
                if (mediaEvent.created_at != null) {
                    if (nextEventSince.isBefore(mediaEvent.created_at)) {
                        nextEventSince = mediaEvent.created_at.plusSeconds(1);
                    }
                }
            }
            // only trigger events if not polling for the first time
            if (!eventSince.isEqual(EPOCH_UTC)) {
                fireMediaEvent(mediaEvent);
            } else {
                mediaEvent.is_new_event = false;
            }
        }
        if (eventSince.isEqual(EPOCH_UTC)) {
            // if we have just finished loading all historical events, send the most recent motion
            Set<BlinkEvents.Media> latestEvents = mediaManager.getLatestMotionEvents();
            for (BlinkEvents.Media event : latestEvents) {
                fireMediaEvent(event);
            }
        }
        eventSince = nextEventSince;
    }

    public final @Nullable BlinkAccount getBlinkAccount() {
        return this.blinkAccount;
    }

    public final AccountConfiguration getConfiguration() {
        return this.config;
    }

    public MediaManager getMediaManager() {
        return mediaManager;
    }

    BlinkCamera getCameraState(CameraConfiguration camera, boolean refresh) throws IOException {
        BlinkAccount account = blinkAccount;
        if (account == null) {
            logger.error("Blink Account is not authenticated yet");
            throw new IOException("Blink Account is not authenticated yet");
        }
        return getCameraState(account, camera, refresh);
    }

    private BlinkCamera getCameraState(BlinkAccount account, CameraConfiguration camera, boolean refresh)
            throws IOException {
        Long cameraId = camera.cameraId;
        BlinkHomescreen devices = getDevices(refresh);

        if (devices == null) {
            throw new IOException("No cameras found for account");
        }
        List<BlinkCamera> listToSearch = null;
        switch (camera.cameraType) {
            case CameraConfiguration.CameraType.CAMERA:
                listToSearch = devices.cameras;
                break;
            case CameraConfiguration.CameraType.DOORBELL:
                listToSearch = devices.doorbells;
                break;
            case CameraConfiguration.CameraType.OWL:
                listToSearch = devices.owls;
                break;
        }
        if (listToSearch == null || listToSearch.isEmpty()) {
            logger.debug("camera type is {}, and its list is empty", camera.cameraType);
            logger.error("Unknown camera {} for account {}", cameraId, account.account.account_id);
            throw new IOException("No cameras of type " + camera.cameraType + " found for account");
        }
        List<BlinkCamera> foundCameras = listToSearch.stream()
                .filter(c -> Objects.equals(c.network_id, camera.networkId)).filter(c -> Objects.equals(c.id, cameraId))
                .collect(Collectors.toUnmodifiableList());
        if (foundCameras.size() > 1) {
            logger.error("More than one camera {} for account {}", cameraId, account.account.account_id);
            throw new IOException("More than one camera found for id " + cameraId);
        } else if (foundCameras.isEmpty()) {
            logger.error("Unknown camera {} for account {} (there are {} other cameras of type {})", cameraId,
                    account.account.account_id, listToSearch.size(), camera.cameraType);
            throw new IOException("Unknown camera " + cameraId);
        }
        BlinkCamera targetCamera = foundCameras.get(0);
        return targetCamera;
    }

    BlinkNetwork getNetworkState(Long networkId, boolean refresh) throws IOException {
        BlinkAccount account = blinkAccount;
        if (account == null) {
            logger.error("Blink Account is not authenticated yet");
            throw new IOException("Blink Account is not authenticated yet");
        }
        return getNetworkState(account, networkId, refresh);
    }

    private BlinkNetwork getNetworkState(BlinkAccount account, Long networkId, boolean refresh) throws IOException {
        BlinkHomescreen devices = getDevices(refresh);
        if (devices == null || devices.networks == null || devices.networks.isEmpty()) {
            logger.error("Unknown network {} for account {}", networkId, account.account.account_id);
            throw new IOException("No networks found for account");
        }
        @SuppressWarnings("null")
        List<BlinkNetwork> networks = devices.networks.stream().filter(n -> n.id.equals(networkId))
                .collect(Collectors.toUnmodifiableList());
        if (networks.size() == 1) {
            return networks.get(0);
        } else if (networks.size() > 1) {
            throw new IOException("More than one network found with id " + networkId);
        }
        logger.error("Unknown network {} for account {}", networkId, account.account.account_id);
        throw new IOException("Unknown network");
    }

    @Nullable
    BlinkSyncModule getSyncModuleState(Long networkId) throws IOException {
        BlinkAccount account = blinkAccount;
        if (account == null) {
            logger.error("Blink Account is not authenticated yet");
            throw new IOException("Blink Account is not authenticated yet");
        }
        return getSyncModuleState(account, networkId);
    }

    @Nullable
    BlinkSyncModule getSyncModuleState(BlinkAccount account, Long networkId) throws IOException {
        BlinkHomescreen devices = getDevices(false);
        if (devices == null || devices.networks == null || devices.networks.isEmpty()) {
            logger.error("Unknown network {} for account {}", networkId, account.account.account_id);
            throw new IOException("No networks found for account");
        }
        @SuppressWarnings("null")
        List<BlinkSyncModule> modules = devices.sync_modules.stream().filter(n -> n.network_id.equals(networkId))
                .collect(Collectors.toUnmodifiableList());
        if (modules.size() == 1) {
            return modules.get(0);
        } else if (modules.size() > 1) {
            throw new IOException("More than one sync module found for network id " + networkId);
        }
        logger.debug("Note: No sync module in network {} for account {}.", networkId, account.account.account_id);
        return null;
    }

    private void fireHomescreenUpdate() {
        streamEventListeners().forEach(EventListener::handleHomescreenUpdate);
    }

    void fireMediaEvent(BlinkEvents.Media mediaEvent) {
        streamEventListeners().forEach(listener -> listener.handleMediaEvent(mediaEvent));
    }

    private Stream<EventListener> streamEventListeners() {
        // -rb removed the filter for status ONLINE, otherwise dead battery cameras will never return online
        // .filter(thing -> thing.getStatus() == ThingStatus.ONLINE)
        List<Thing> tmp = getThing().getThings();
        int countThings = tmp.size();
        logger.trace("There are {} Things which are listening to events", countThings);
        return getThing().getThings().stream().map(Thing::getHandler).filter(Objects::nonNull)
                .map(EventListener.class::cast);
    }

    /**
     * This is effectively a pass-through function to allow the MediaManager to retrieve an
     * image or video from the Blink servers, without itself having access to the service
     * objects itself.
     *
     * @param uri of the image/video, probably from the motion event / BlinkEvent
     * @return the raw bytes of the image / video
     * @throws IOException
     */
    public byte[] getImage(String uri) throws IOException {
        return blinkService.getImage(blinkAccount, uri);
    }
}
