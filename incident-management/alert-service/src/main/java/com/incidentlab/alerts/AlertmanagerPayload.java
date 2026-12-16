package com.incidentlab.alerts;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
record AlertmanagerPayload(@NotNull @Pattern(regexp = "4") String version, @Min(0) @Max(0) Integer truncatedAlerts,
                           @NotNull @Size(min = 1, max = 100) List<@NotNull @Valid Notification> alerts) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Notification(@NotNull @Pattern(regexp = "[0-9a-f]{16}") String fingerprint,
                        @NotNull @Pattern(regexp = "firing|resolved") String status,
                        @NotNull @Size(max = 35) String startsAt, @Size(max = 35) String endsAt,
                        @NotNull @Valid Labels labels) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Labels(@JsonProperty("alertname") @NotNull @Pattern(regexp = "[A-Za-z0-9_.:-]{1,128}") String name,
                  @Pattern(regexp = "[A-Za-z0-9_.:-]{1,64}") String service,
                  @Pattern(regexp = "[A-Za-z0-9_.:-]{1,64}") String severity) {}
}
