package com.tomatolive.auth.security;

import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.tomatolive.common.exception.UnauthorizedException;
import com.tomatolive.user.entity.User;
import com.tomatolive.user.entity.UserRole;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

	private static final String ISSUER = "tomato-live";
	private static final String CLAIM_ROLE = "role";
	private static final String CLAIM_EMAIL = "email";

	private final JwtProperties jwtProperties;
	private final Clock clock;

	public JwtService(JwtProperties jwtProperties, Clock clock) {
		this.jwtProperties = jwtProperties;
		this.clock = clock;
	}

	public String generateToken(User user) {
		return generateToken(user.getId(), user.getRole(), user.getEmail());
	}

	public String generateToken(Long userId, UserRole role, String email) {
		try {
			Instant now = clock.instant();
			Instant expiry = now.plusSeconds(jwtProperties.getExpirationSeconds());

			JWTClaimsSet claims = new JWTClaimsSet.Builder()
					.issuer(ISSUER)
					.subject(String.valueOf(userId))
					.claim(CLAIM_ROLE, role.name())
					.claim(CLAIM_EMAIL, email)
					.issueTime(Date.from(now))
					.expirationTime(Date.from(expiry))
					.build();

			JWSHeader header = new JWSHeader(JWSAlgorithm.HS256);
			SignedJWT signedJWT = new SignedJWT(header, claims);
			JWSSigner signer = new MACSigner(jwtProperties.getValidatedSecretBytes());
			signedJWT.sign(signer);
			return signedJWT.serialize();
		} catch (JOSEException ex) {
			throw new IllegalStateException("Failed to sign JWT token", ex);
		}
	}

	public AuthenticatedUser parseAndValidate(String token) {
		if (token == null || token.isBlank()) {
			throw new UnauthorizedException("INVALID_TOKEN", "Invalid or missing authentication token");
		}
		try {
			SignedJWT signedJWT = SignedJWT.parse(token);
			if (!JWSAlgorithm.HS256.equals(signedJWT.getHeader().getAlgorithm())) {
				throw new UnauthorizedException("INVALID_TOKEN", "Unsupported JWT signing algorithm");
			}

			JWSVerifier verifier = new MACVerifier(jwtProperties.getValidatedSecretBytes());
			if (!signedJWT.verify(verifier)) {
				throw new UnauthorizedException("INVALID_TOKEN", "Invalid JWT signature");
			}

			JWTClaimsSet claims = signedJWT.getJWTClaimsSet();
			Date expiration = claims.getExpirationTime();
			if (expiration == null || !expiration.toInstant().isAfter(clock.instant())) {
				throw new UnauthorizedException("TOKEN_EXPIRED", "Authentication token has expired");
			}

			if (!ISSUER.equals(claims.getIssuer())) {
				throw new UnauthorizedException("INVALID_TOKEN", "Invalid token issuer");
			}

			String subject = claims.getSubject();
			String roleClaim = claims.getStringClaim(CLAIM_ROLE);
			String emailClaim = claims.getStringClaim(CLAIM_EMAIL);
			if (subject == null || roleClaim == null) {
				throw new UnauthorizedException("INVALID_TOKEN", "Token missing required claims");
			}

			Long userId = Long.parseLong(subject);
			UserRole role = UserRole.valueOf(roleClaim);
			return new AuthenticatedUser(userId, role, emailClaim);
		} catch (UnauthorizedException ex) {
			throw ex;
		} catch (ParseException | JOSEException | IllegalArgumentException ex) {
			throw new UnauthorizedException("INVALID_TOKEN", "Invalid authentication token");
		}
	}

	public long getExpirationSeconds() {
		return jwtProperties.getExpirationSeconds();
	}

}
