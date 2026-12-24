package com.example.eventsphere.dto;

import com.example.eventsphere.utils.LocationUtil;
import lombok.Data;
import org.locationtech.jts.geom.Point;

import java.time.LocalDateTime;
import java.util.List;

@Data
public class PublicEventCardDTO {
    private String title;
    private String organization;
    private String category;
    private String slug;
    private String image;
    private LocalDateTime start;
    private String venue;
    private String city;
    private String state;
    private String country;
    private List<String> tags;
    private LocalDateTime end;
    private String address;
    private Double latitude;
    private Double longitude;

    public PublicEventCardDTO(String title, String organization, String category, String slug,
                              String image, LocalDateTime start, String venue, String city,
                              String state, String country, List<String> tags,
                              LocalDateTime end, String address, Point location) {
        this.title = title;
        this.organization = organization;
        this.category = category;
        this.slug = slug;
        this.image = image;
        this.start = start;
        this.venue = venue;
        this.city = city;
        this.state = state;
        this.country = country;
        this.tags = tags;
        this.end = end;
        this.address = address;
        this.latitude = LocationUtil.getLat(location);
        this.longitude = LocationUtil.getLon(location);
    }
}