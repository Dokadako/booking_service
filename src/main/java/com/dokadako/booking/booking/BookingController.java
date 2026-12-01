package com.dokadako.booking.booking;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.dokadako.booking.auth.CurrentUser;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/bookings")
class BookingController {

    private final BookingService bookingService;

    BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    BookingDtos.BookingResponse create(JwtAuthenticationToken token,
                                       @Valid @RequestBody BookingDtos.CreateBookingRequest request) {
        return bookingService.create(CurrentUser.from(token).id(), request);
    }

    @GetMapping("/my")
    Page<BookingDtos.BookingResponse> findMine(
            JwtAuthenticationToken token,
            @PageableDefault(size = 20, sort = "startsAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return bookingService.findByUser(CurrentUser.from(token).id(), pageable);
    }

    /** Cancels the booking; it stays in the history with status CANCELLED and frees its slot. */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@PathVariable long id, JwtAuthenticationToken token) {
        bookingService.cancel(id, CurrentUser.from(token));
    }
}
