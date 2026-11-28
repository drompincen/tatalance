package com.tatalance.agent;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tatalance.ride.Ride;
import com.tatalance.ride.RideController;
import org.springframework.stereotype.Component;

import java.util.Map;

/** Books a ride that the agent suggested from untrusted input (e.g. a client email), after owner approval. */
@Component
public class CreateRideAction implements ApprovalAction {
    public static final String NAME = "create_ride";

    private final RideController rides;
    private final ObjectMapper mapper;

    public CreateRideAction(RideController rides, ObjectMapper mapper) {
        this.rides = rides;
        this.mapper = mapper.copy().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    @Override
    public String name() { return NAME; }

    @Override
    public String execute(Map<String, Object> args) {
        Ride ride = mapper.convertValue(args, Ride.class);
        Object profileId = args.get("profileId");
        Ride saved = rides.create(ride, profileId == null ? null : String.valueOf(profileId));
        return "Booked ride for " + saved.getClientName() + " at " + saved.getPickupDateTime() + " (id " + saved.getId() + ")";
    }
}
