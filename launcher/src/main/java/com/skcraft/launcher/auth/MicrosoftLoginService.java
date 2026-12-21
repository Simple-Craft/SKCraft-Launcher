package com.skcraft.launcher.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.skcraft.launcher.auth.microsoft.MicrosoftWebAuthorizer;
import com.skcraft.launcher.auth.microsoft.MinecraftServicesAuthorizer;
import com.skcraft.launcher.auth.microsoft.OauthResult;
import com.skcraft.launcher.auth.microsoft.WamAuthorizer;
import com.skcraft.launcher.auth.microsoft.XboxTokenAuthorizer;
import com.skcraft.launcher.auth.microsoft.model.McAuthResponse;
import com.skcraft.launcher.auth.microsoft.model.McProfileResponse;
import com.skcraft.launcher.auth.microsoft.model.TokenResponse;
import com.skcraft.launcher.auth.microsoft.model.XboxAuthorization;
import com.skcraft.launcher.auth.skin.MinecraftSkinService;
import com.skcraft.concurrency.SettableProgress;
import com.skcraft.launcher.util.HttpRequest;
import com.skcraft.launcher.util.SharedLocale;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.java.Log;

import java.awt.*;
import java.io.IOException;
import java.net.URL;
import java.util.Collections;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Level;

import static com.skcraft.launcher.util.HttpRequest.url;

@RequiredArgsConstructor
@Log
public class MicrosoftLoginService implements LoginService {
	private static final URL MS_TOKEN_URL = url("https://login.live.com/oauth20_token.srf");

	private final String clientId;
	/** Native Windows sign-in, or {@code null} where it is unavailable. */
	private final WamAuthorizer wamAuthorizer;

	/**
	 * Whether {@link #login} will use the native Windows sign-in before the browser.
	 */
	public boolean isNativeLoginAvailable() {
		return wamAuthorizer != null;
	}

	/**
	 * Trigger a full login sequence with the Microsoft authenticator. On Windows this uses
	 * the native account picker and falls back to the browser if that fails.
	 *
	 * @param parent window to parent the native account picker to
	 * @param progress progress to update with the current status
	 * @param oauthDone Callback called when OAuth is complete and automatic login is about to begin.
	 * @return Valid {@link Session} instance representing the logged-in player,
	 *         or {@code null} if the user cancelled the native sign-in.
	 * @throws IOException if any I/O error occurs.
	 * @throws InterruptedException if the current thread is interrupted
	 * @throws AuthenticationException if authentication fails in any way, this is thrown with a human-useful message.
	 */
	public Session login(Window parent, SettableProgress progress, Receiver oauthDone)
			throws IOException, InterruptedException, AuthenticationException {
		if (wamAuthorizer != null) {
			try {
				WamAuthorizer.Result result = wamAuthorizer.login(parent);
				if (result == null) {
					return null;
				}

				oauthDone.tell();
				Profile session = performLogin(result.getAccessToken(), null);
				session.setWamAccountId(result.getHomeAccountId());
				return session;
			} catch (WamAuthorizer.WamException e) {
				log.log(Level.WARNING, "Native Windows sign-in failed, falling back to the browser", e);
				progress.set(SharedLocale.tr("login.microsoft.seeBrowser"), -1);
			}
		}

		return loginWithBrowser(oauthDone);
	}

	private Session loginWithBrowser(Receiver oauthDone) throws IOException, InterruptedException, AuthenticationException {
		MicrosoftWebAuthorizer authorizer = new MicrosoftWebAuthorizer(clientId);
		OauthResult auth = authorizer.authorize();

		if (auth.isError()) {
			OauthResult.Error error = (OauthResult.Error) auth;
			throw new AuthenticationException(error.getErrorMessage());
		}

		TokenResponse response = exchangeToken(form -> {
			form.add("grant_type", "authorization_code");
			form.add("redirect_uri", authorizer.getRedirectUri());
			form.add("code", ((OauthResult.Success) auth).getAuthCode());
		});

		oauthDone.tell();
		Profile session = performLogin(response.getAccessToken(), null);
		session.setRefreshToken(response.getRefreshToken());

		return session;
	}

	@Override
	public Session restore(SavedSession savedSession)
			throws IOException, InterruptedException, AuthenticationException {
		if (savedSession.getWamAccountId() != null) {
			return restoreWithWam(savedSession);
		}

		TokenResponse response = exchangeToken(form -> {
			form.add("grant_type", "refresh_token");
			form.add("refresh_token", savedSession.getRefreshToken());
		});

		Profile session = performLogin(response.getAccessToken(), savedSession);
		session.setRefreshToken(response.getRefreshToken());

		return session;
	}

	private Session restoreWithWam(SavedSession savedSession)
			throws IOException, InterruptedException, AuthenticationException {
		if (wamAuthorizer == null) {
			// Signed in natively before, but native sign-in is unavailable now: ask to sign in again
			throw new AuthenticationException("Windows sign-in is unavailable", true);
		}

		WamAuthorizer.Result result;
		try {
			result = wamAuthorizer.refresh(savedSession.getWamAccountId());
		} catch (WamAuthorizer.WamException e) {
			log.log(Level.WARNING, "Could not refresh the Windows sign-in", e);
			throw new AuthenticationException(e.getMessage(), true);
		}

		Profile session = performLogin(result.getAccessToken(), savedSession);
		session.setWamAccountId(result.getHomeAccountId());
		return session;
	}

	/**
	 * Forget a natively signed-in account in Windows for this app. Failures are ignored.
	 */
	public void signOut(SavedSession savedSession) {
		if (wamAuthorizer != null && savedSession.getWamAccountId() != null) {
			wamAuthorizer.signOut(savedSession.getWamAccountId());
		}
	}

	private TokenResponse exchangeToken(Consumer<HttpRequest.Form> formConsumer)
			throws IOException, InterruptedException, AuthenticationException {
		HttpRequest.Form form = HttpRequest.Form.form();
		form.add("client_id", clientId);
		formConsumer.accept(form);

		return HttpRequest.post(MS_TOKEN_URL)
				.bodyForm(form)
				.execute()
				.expectResponseCodeOr(200, (req) -> {
					TokenError error = req.returnContent().asJson(TokenError.class);

					return new AuthenticationException(error.errorDescription, true);
				})
				.returnContent()
				.asJson(TokenResponse.class);
	}

	private Profile performLogin(String microsoftToken, SavedSession previous)
			throws IOException, InterruptedException, AuthenticationException {
		XboxAuthorization xboxAuthorization = XboxTokenAuthorizer.authorizeWithXbox(microsoftToken);
		McAuthResponse auth = MinecraftServicesAuthorizer.authorizeWithMinecraft(xboxAuthorization);
		McProfileResponse profile = MinecraftServicesAuthorizer.getUserProfile(auth);

		Profile session = new Profile(auth, profile);
		if (previous != null && previous.getAvatarImage() != null) {
			session.setAvatarImage(previous.getAvatarImage());
		} else {
			session.setAvatarImage(MinecraftSkinService.fetchSkinHead(profile));
		}

		return session;
	}

	@Data
	public static class Profile implements Session {
		private final McAuthResponse auth;
		private final McProfileResponse profile;
		private final Map<String, String> userProperties = Collections.emptyMap();
		private String refreshToken;
		private String wamAccountId;
		private byte[] avatarImage;

		@Override
		public String getUuid() {
			return profile.getUuid();
		}

		@Override
		public String getName() {
			return profile.getName();
		}

		@Override
		public String getAccessToken() {
			return auth.getAccessToken();
		}

		@Override
		public String getSessionToken() {
			return String.format("token:%s:%s", getAccessToken(), getUuid());
		}

		@Override
		public UserType getUserType() {
			return UserType.MICROSOFT;
		}

		@Override
		public boolean isOnline() {
			return true;
		}

		@Override
		public SavedSession toSavedSession() {
			SavedSession savedSession = new SavedSession();

			savedSession.setType(getUserType());
			savedSession.setUsername(getName());
			savedSession.setUuid(getUuid());
			savedSession.setAccessToken(getAccessToken());
			savedSession.setRefreshToken(getRefreshToken());
			savedSession.setWamAccountId(getWamAccountId());
			savedSession.setAvatarImage(getAvatarImage());

			return savedSession;
		}
	}

	@Data
	@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
	@JsonIgnoreProperties(ignoreUnknown = true)
	private static class TokenError {
		private String error;
		private String errorDescription;
	}

	@FunctionalInterface
	public interface Receiver {
		void tell();
	}
}
