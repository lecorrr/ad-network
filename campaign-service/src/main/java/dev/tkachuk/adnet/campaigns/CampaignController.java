package dev.tkachuk.adnet.campaigns;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The addresses for advertisers. */
@RestController
@RequestMapping("/v1/campaigns")
class CampaignController {

    private final CampaignService campaigns;
    private final Reports reports;

    CampaignController(CampaignService campaigns, Reports reports) {
        this.campaigns = campaigns;
        this.reports = reports;
    }

    @PostMapping
    ResponseEntity<Campaign> create(@AuthenticationPrincipal Advertiser caller, @RequestBody CampaignTerms terms) {
        Campaign campaign = campaigns.create(caller.id(), terms);
        return ResponseEntity.created(URI.create("/v1/campaigns/" + campaign.id()))
                .body(campaign);
    }

    @GetMapping
    List<Campaign> list(
            @AuthenticationPrincipal Advertiser caller,
            @RequestParam(defaultValue = "0") int after,
            @RequestParam(defaultValue = "50") int limit) {
        return campaigns.list(caller.id(), after, limit);
    }

    @GetMapping("/{id}")
    Campaign get(@AuthenticationPrincipal Advertiser caller, @PathVariable int id) {
        return campaigns.get(caller.id(), id);
    }

    @PutMapping("/{id}")
    Campaign change(
            @AuthenticationPrincipal Advertiser caller,
            @PathVariable int id,
            @RequestParam long version,
            @RequestBody CampaignTerms terms) {
        return campaigns.change(caller.id(), id, version, terms);
    }

    @GetMapping("/{id}/report")
    List<Reports.Day> report(
            @AuthenticationPrincipal Advertiser caller,
            @PathVariable int id,
            @RequestParam LocalDate from,
            @RequestParam LocalDate to) {
        return reports.days(campaigns.get(caller.id(), id).id(), from, to);
    }
}
