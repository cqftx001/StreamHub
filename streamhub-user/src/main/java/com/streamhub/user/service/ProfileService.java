package com.streamhub.user.service;

import com.streamhub.common.event.AccountRegisteredEvent;
import com.streamhub.user.dto.UpdateProfile;
import com.streamhub.user.error.UserErrorCode;
import com.streamhub.user.error.UserException;
import com.streamhub.user.mapper.ProfileMapper;
import com.streamhub.user.vo.UserProfile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Service
public class ProfileService {
    private final ProfileMapper profiles;

    public ProfileService(ProfileMapper profiles) {
        this.profiles = profiles;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void registered(AccountRegisteredEvent event) {
        initialize(event.accountId());
    }

    private void initialize(long id) {
        profiles.createProfile(id);
        profiles.createStats(id);
    }

    public UserProfile get(long id) {
        UserProfile profile = profiles.find(id);
        if (profile == null) {
            throw new UserException(UserErrorCode.NOT_FOUND);
        }
        return profile;
    }

    // Repair a missed registration callback or an account created before V2001.
    // Only a verified principal may supply this id.
    @Transactional
    public UserProfile current(long accountId) {
        UserProfile profile = profiles.find(accountId);
        if (profile != null) {
            return profile;
        }
        initialize(accountId);
        return get(accountId);
    }

    @Transactional
    public UserProfile update(long accountId, UpdateProfile profile) {
        current(accountId);
        profiles.update(accountId, profile);
        return get(accountId);
    }
}
