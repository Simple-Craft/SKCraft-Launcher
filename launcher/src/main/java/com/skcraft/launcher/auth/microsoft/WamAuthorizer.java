package com.skcraft.launcher.auth.microsoft;

import com.microsoft.aad.msal4j.IAccount;
import com.microsoft.aad.msal4j.IAuthenticationResult;
import com.microsoft.aad.msal4j.ITenantProfile;
import com.microsoft.aad.msal4j.InteractiveRequestParameters;
import com.microsoft.aad.msal4j.PublicClientApplication;
import com.microsoft.aad.msal4j.SilentParameters;
import com.microsoft.aad.msal4jbrokers.Broker;
import com.sun.jna.Native;
import lombok.Value;
import lombok.extern.java.Log;
import org.apache.commons.lang.SystemUtils;

import java.awt.*;
import java.net.MalformedURLException;
import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.logging.Level;

/**
 * Signs in with the Windows Web Account Manager (WAM) through MSAL Java's broker
 * support. This shows the native Windows account picker and can reuse the
 * Microsoft account already signed in to Windows.
 *
 * <p>The broker keeps the refresh token itself, so callers persist the
 * {@link Result#getHomeAccountId() home account ID} and pass it to
 * {@link #refresh(String)} later.</p>
 */
@Log
public class WamAuthorizer {
	private static final String AUTHORITY = "https://login.microsoftonline.com/consumers/";
	/**
	 * Through WAM, plain {@code offline_access} is dropped and the legacy MBI_SSL scope is refused;
	 * these Xbox-specific scopes are the ones the broker accepts for third-party apps.
	 */
	private static final Set<String> SCOPES =
			Collections.unmodifiableSet(new HashSet<>(Arrays.asList("XboxLive.signin", "XboxLive.offline_access")));

	private final String clientId;
	private final PublicClientApplication app;

	private WamAuthorizer(String clientId, PublicClientApplication app) {
		this.clientId = clientId;
		this.app = app;
	}

	/**
	 * Create an authorizer if WAM can be used on this machine.
	 *
	 * @return the authorizer, or {@code null} if not on Windows or MSALRuntime fails to start
	 */
	public static WamAuthorizer createIfAvailable(String clientId) {
		if (!SystemUtils.IS_OS_WINDOWS) {
			return null;
		}

		try {
			Broker broker = new Broker.Builder().supportWindows(true).build();
			if (Boolean.getBoolean("skcraft.wamDebug")) {
				broker.enableBrokerLogging(true);
				broker.enableBrokerPIILogging(true);
			}
			if (!broker.isBrokerAvailable()) {
				log.warning("Windows account broker (WAM) is not available");
				return null;
			}

			PublicClientApplication app = PublicClientApplication.builder(clientId)
					.authority(AUTHORITY)
					.broker(broker)
					.build();

			return new WamAuthorizer(clientId, app);
		} catch (Throwable t) {
			// Broker's static initialiser loads a native DLL and throws errors, not just exceptions
			log.log(Level.WARNING, "Could not initialise the Windows account broker (WAM)", t);
			return null;
		}
	}

	/**
	 * Show the native Windows account picker.
	 *
	 * @param parent window to parent the picker to, or {@code null}
	 * @return the result, or {@code null} if the user cancelled
	 */
	public Result login(Window parent) throws WamException, InterruptedException {
		InteractiveRequestParameters params = InteractiveRequestParameters
				// msal4j validates this as a loopback URI before handing off to the broker;
				// WAM itself uses ms-appx-web://microsoft.aad.brokerplugin/{clientId}
				.builder(URI.create("http://localhost"))
				.scopes(SCOPES)
				.windowHandle(windowHandle(parent))
				.build();

		try {
			return toResult(app.acquireToken(params).get());
		} catch (ExecutionException e) {
			if (isCancellation(e.getCause())) {
				return null;
			}
			throw new WamException("Windows sign-in failed", e.getCause());
		} catch (RuntimeException | LinkageError e) {
			// msal4j can throw before the request starts (e.g. MsalClientException for bad
			// parameters), and the native library can fail to link; treat both as a failed sign-in
			throw new WamException("Windows sign-in failed", e);
		}
	}

	/**
	 * Get a fresh access token for an account signed in earlier, without UI.
	 */
	public Result refresh(String homeAccountId) throws WamException, InterruptedException {
		SilentParameters params = SilentParameters.builder(SCOPES, new BrokerAccount(homeAccountId)).build();

		try {
			return toResult(app.acquireTokenSilently(params).get());
		} catch (ExecutionException e) {
			throw new WamException("Windows silent sign-in failed", e.getCause());
		} catch (MalformedURLException | RuntimeException | LinkageError e) {
			throw new WamException("Windows silent sign-in failed", e);
		}
	}

	/**
	 * Forget an account in the broker for this app. Failures are logged and ignored.
	 */
	public void signOut(String homeAccountId) {
		try {
			app.removeAccount(new BrokerAccount(homeAccountId)).get();
		} catch (Exception e) {
			log.log(Level.INFO, "Could not sign out of the Windows account broker", e);
		}
	}

	private static Result toResult(IAuthenticationResult result) {
		return new Result(result.accessToken(), result.account().homeAccountId());
	}

	private static long windowHandle(Window parent) {
		if (parent == null || !parent.isDisplayable()) {
			return 0;
		}
		try {
			return Native.getComponentID(parent);
		} catch (Throwable t) {
			log.log(Level.FINE, "Could not get native window handle", t);
			return 0;
		}
	}

	private static boolean isCancellation(Throwable t) {
		for (; t != null; t = t.getCause()) {
			String message = t.getMessage();
			if (message != null && message.toLowerCase().contains("cancel")) {
				return true;
			}
		}
		return false;
	}

	@Value
	public static class Result {
		String accessToken;
		String homeAccountId;
	}

	public static class WamException extends Exception {
		public WamException(String message, Throwable cause) {
			super(message + (cause != null && cause.getMessage() != null ? ": " + cause.getMessage() : ""), cause);
		}
	}

	/**
	 * The broker only needs the home account ID to find a cached account.
	 */
	@Value
	private static class BrokerAccount implements IAccount {
		String homeAccountId;

		@Override
		public String homeAccountId() {
			return homeAccountId;
		}

		@Override
		public String environment() {
			return "login.microsoftonline.com";
		}

		@Override
		public String username() {
			return null;
		}

		@Override
		public Map<String, ITenantProfile> getTenantProfiles() {
			return Collections.emptyMap();
		}
	}
}
