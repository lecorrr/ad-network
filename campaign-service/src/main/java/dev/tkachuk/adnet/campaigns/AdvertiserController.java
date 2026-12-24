package dev.tkachuk.adnet.campaigns;

import dev.tkachuk.adnet.campaigns.RefusedException.Reason;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Lets the operator of the network add advertisers. */
@RestController
class AdvertiserController {

    private static final int MAX_NAME_LENGTH = 100;

    private final AdvertiserRepository advertisers;

    AdvertiserController(AdvertiserRepository advertisers) {
        this.advertisers = advertisers;
    }

    record NewAdvertiser(String name) {
        NewAdvertiser {
            if (isMissing(name) || name.length() > MAX_NAME_LENGTH) {
                throw new IllegalArgumentException("a name has 1 to " + MAX_NAME_LENGTH + " characters");
            }
        }

        private static boolean isMissing(@Nullable String value) {
            return value == null || value.isBlank();
        }
    }

    /** @param key shown this once. The service keeps only its hash and cannot tell it again. */
    record WithKey(int id, String name, String key) {}

    @PostMapping("/v1/advertisers")
    @ResponseStatus(HttpStatus.CREATED)
    WithKey create(@RequestBody NewAdvertiser wanted) {
        ApiKey key = ApiKey.random();
        try {
            Advertiser advertiser = advertisers.insert(wanted.name(), key);
            return new WithKey(advertiser.id(), advertiser.name(), key.value());
        } catch (DuplicateKeyException e) {
            throw new RefusedException(
                    Reason.CONFLICT, "there is an advertiser named '" + wanted.name() + "' already", e);
        }
    }
}
