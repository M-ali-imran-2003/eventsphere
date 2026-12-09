package com.example.eventsphere.repository;

import com.example.eventsphere.entity.DeviceToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface DeviceTokenRepository extends JpaRepository<DeviceToken, UUID> {

    List<DeviceToken> findByUserIdIn(Collection<UUID> userIds);

    /**
     * Atomic upsert by token: inserts, or (if the token already exists) moves it to this user
     * and refreshes platform + last_seen_at. Race-free, no read-then-write.
     */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO device_tokens (id, user_id, token, platform, created_at, last_seen_at)
            VALUES (:id, :userId, :token, :platform, :now, :now)
            ON CONFLICT (token) DO UPDATE
            SET user_id = EXCLUDED.user_id,
                platform = EXCLUDED.platform,
                last_seen_at = EXCLUDED.last_seen_at
            """, nativeQuery = true)
    int upsert(@Param("id") UUID id,
               @Param("userId") UUID userId,
               @Param("token") String token,
               @Param("platform") String platform,
               @Param("now") LocalDateTime now);

    @Modifying
    @Transactional
    @Query("DELETE FROM DeviceToken d WHERE d.userId = :userId AND d.token = :token")
    int deleteByUserIdAndToken(@Param("userId") UUID userId, @Param("token") String token);

    @Modifying
    @Transactional
    @Query("DELETE FROM DeviceToken d WHERE d.token IN :tokens")
    int purgeTokens(@Param("tokens") Collection<String> tokens);

    @Modifying
    @Transactional
    @Query("DELETE FROM DeviceToken d WHERE d.userId = :userId")
    int deleteByUserId(@Param("userId") UUID userId);
}