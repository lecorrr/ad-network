package dev.tkachuk.adnet.campaigns;

import dev.tkachuk.adnet.campaigns.RefusedException.Reason;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/** What an advertiser may do with their campaigns. Every method takes the advertiser from the key, never from the request. */
@Service
class CampaignService {

    static final int LARGEST_PAGE = 100;

    private final CampaignRepository campaigns;

    CampaignService(CampaignRepository campaigns) {
        this.campaigns = campaigns;
    }

    Campaign create(int advertiserId, CampaignTerms terms) {
        try {
            return get(advertiserId, campaigns.insert(advertiserId, terms));
        } catch (DuplicateKeyException e) {
            throw nameIsTaken(terms, e);
        }
    }

    Campaign get(int advertiserId, int id) {
        return campaigns
                .find(advertiserId, id)
                .orElseThrow(() -> new RefusedException(Reason.NOT_FOUND, "you have no campaign " + id));
    }

    List<Campaign> list(int advertiserId, int afterId, int limit) {
        if (limit < 1 || limit > LARGEST_PAGE) {
            throw new RefusedException(Reason.INVALID, "a page has 1 to " + LARGEST_PAGE + " campaigns");
        }
        return campaigns.list(advertiserId, afterId, limit);
    }

    /** @param version the one that the caller has seen, so that nobody overwrites what they do not know about */
    Campaign change(int advertiserId, int id, long version, CampaignTerms terms) {
        try {
            if (campaigns.update(advertiserId, id, version, terms)) {
                return get(advertiserId, id);
            }
        } catch (DuplicateKeyException e) {
            throw nameIsTaken(terms, e);
        }
        Campaign current = get(advertiserId, id);
        throw new RefusedException(
                Reason.CONFLICT, "campaign " + id + " is at version " + current.version() + " and not at " + version);
    }

    private static RefusedException nameIsTaken(CampaignTerms terms, DuplicateKeyException cause) {
        return new RefusedException(Reason.CONFLICT, "you have a campaign named '" + terms.name() + "' already", cause);
    }
}
