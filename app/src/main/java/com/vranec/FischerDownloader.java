package com.vranec;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vranec.model.csv.Result;
import com.vranec.model.csv.ResultProvider;
import com.vranec.model.fischer.FischerSearchResults;
import com.vranec.model.fischer.InnerFlight;
import com.vranec.model.fischer.Tour;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

@Slf4j
@RequiredArgsConstructor
public class FischerDownloader implements ResultProvider {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();
    // Searching dd..dd+8 with 7 or 8 nights finds tours departing on dd or dd+1.
    private static final int SEARCH_WINDOW_DAYS = 8;
    // Fischer sometimes resets the connection in the middle of a large response.
    private static final int MAX_ATTEMPTS = 3;
    private final Configuration configuration;

    static {
        OBJECT_MAPPER.findAndRegisterModules();
        OBJECT_MAPPER.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    private List<Tour> getTours() {
        List<Tour> result = new ArrayList<>();
        for (String listing : configuration.getListings()) {
            result.addAll(getTours(listing));
        }
        return result;
    }

    /**
     * Searches every departure day between the listing's dd and rd, because Fischer returns only one term per hotel.
     */
    @SneakyThrows
    private Collection<Tour> getTours(String listing) {
        var firstDate = LocalDate.parse(getParameter(listing, "dd"));
        var lastReturnDate = LocalDate.parse(getParameter(listing, "rd"));

        List<Tour> result = new ArrayList<>();
        for (var date = firstDate; !date.plusDays(SEARCH_WINDOW_DAYS).isAfter(lastReturnDate); date = date.plusDays(1)) {
            var url = listing
                    .replace("dd=" + firstDate, "dd=" + date)
                    .replace("rd=" + lastReturnDate, "rd=" + date.plusDays(SEARCH_WINDOW_DAYS));
            var results = getResults(url);
            if (results.getToursCount() > results.getTours().size()) {
                // pitg is the number of tours to return, counted from the first one.
                results = getResults(url + "&pitg=" + results.getToursCount());
            }
            result.addAll(results.getTours());
            log.info("{}: {} tours, results so far: {}", date, results.getTours().size(), result.size());
        }
        return result;
    }

    private static String getParameter(String url, String name) {
        var matcher = Pattern.compile("[?&]" + name + "=([^&]+)").matcher(url);
        if (!matcher.find()) {
            throw new IllegalArgumentException("Listing has no " + name + " parameter: " + url);
        }
        return matcher.group(1);
    }

    private static FischerSearchResults getResults(String url) throws IOException, InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                return download(url);
            } catch (IOException e) {
                if (attempt == MAX_ATTEMPTS) {
                    throw e;
                }
                log.warn("Download failed ({}), attempt {} of {}.", e.getMessage(), attempt, MAX_ATTEMPTS);
                Thread.sleep(Duration.ofSeconds(10L * attempt));
            }
        }
    }

    private static FischerSearchResults download(String url) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(url))
                .header("Accept-Encoding", "gzip")
                .timeout(Duration.ofMinutes(5))
                .build();
        var response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
        var gzipped = response.headers().firstValue("Content-Encoding").filter("gzip"::equalsIgnoreCase).isPresent();
        try (var body = gzipped ? new GZIPInputStream(response.body()) : response.body()) {
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode() + " from " + url);
            }
            return OBJECT_MAPPER.readValue(body, FischerSearchResults.class);
        }
    }

    @Override
    public List<Result> getResults() {
        return getTours().stream()
                .map(this::toResult)
                .filter(Objects::nonNull)
                .toList();
    }

    private Result toResult(Tour tour) {
        var departureTime = tour.getTour().getFlight().getDeparture().getSegments().getFirst().getDate().getFrom().toLocalTime();
        var arrivalTime = tour.getTour().getFlight().getArrival().getSegments().getFirst().getDate().getFrom().toLocalTime();
        var name = tour.getHotel().getName();
        if (isNotValid(departureTime) || isNotValid(arrivalTime)) {
            log.info("Skipping {} tour with invalid departure or arrival time.", name);
            return null;
        }
        int flightDurationMinutes = getFlightDurationMinutes(tour);
        if (isNotValid(flightDurationMinutes)) {
            log.info("Skipping {} tour with invalid flight duration.", name);
            return null;
        }
        var tags = tour.getHotel().getTags();
        return Result.builder()
                .name(name)
                .priceCzk(tour.getTour().getPrice().getTotal().intValue())
                .tripAdvisorRating(tour.getHotel().getReview().getTripAdvisor().getResult())
                .tripAdvisorReviewCount(tour.getHotel().getReview().getTripAdvisor().getReviewersCount())
                .flightDurationMinutes(flightDurationMinutes)
                .departureTime(departureTime)
                .arrivalTime(arrivalTime)
                .country(tour.getHotel().getBreadcrumbs().getCountry())
                .county(tour.getHotel().getBreadcrumbs().getDestination())
                .city(tour.getHotel().getBreadcrumbs().getArea())
                .hasTobogan(tags.contains("Skluzavky a tobogány") || tags.contains("Aquapark v hotelu"))
                .link("https://www.fischer.cz" + tour.getDetailUrl())
                .build();
    }

    private boolean isNotValid(int flightDurationMinutes) {
        return flightDurationMinutes > configuration.getMaxFlightDurationMinutes();
    }

    private boolean isNotValid(LocalTime time) {
        return time.isBefore(configuration.getMinDepartureTime()) || time.isAfter(configuration.getMaxDepartureTime());
    }

    private static int getFlightDurationMinutes(Tour tour) {
        InnerFlight departure = tour.getTour().getFlight().getDeparture();
        InnerFlight arrival = tour.getTour().getFlight().getArrival();
        return (departure.getDuration() + arrival.getDuration()) / 2;
    }
}
