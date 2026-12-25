package com.example.deliverytracker.delivery.controller;

import com.example.deliverytracker.delivery.dto.DeliveryFailRequest;
import com.example.deliverytracker.delivery.dto.DeliveryRequest;
import com.example.deliverytracker.delivery.dto.DeliveryResponse;
import com.example.deliverytracker.delivery.entity.DeliveryStatus;
import com.example.deliverytracker.delivery.service.DeliveryService;
import com.example.deliverytracker.rider.dto.RiderLocationResponse;
import com.example.deliverytracker.rider.entity.Rider;
import com.example.deliverytracker.rider.repository.RiderRepository;
import com.example.deliverytracker.user.entity.User;
import com.example.deliverytracker.user.entity.UserDetailsImpl;
import jakarta.persistence.EntityNotFoundException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Optional;


@RequiredArgsConstructor
@RequestMapping("/api")
@RestController
public class DeliveryController {

    private final DeliveryService deliveryService;

    private final RiderRepository riderRepository;

    @PreAuthorize("hasRole('STORE_OWNER')")
    @PostMapping("/orders/{orderId}/deliveries")
    public ResponseEntity<DeliveryResponse> createDeliveryForOrder(@PathVariable Long orderId, @RequestBody DeliveryRequest request, @AuthenticationPrincipal UserDetailsImpl userDetails){

        DeliveryResponse response = deliveryService.requestDelivery(orderId, request, userDetails.getUser());

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PreAuthorize("hasRole('RIDER')")
    @GetMapping("/delivery/available")
    public ResponseEntity<Page<DeliveryResponse>> getAvailableDeliveries(@PageableDefault(size = 10) Pageable pageable) {

        Page<DeliveryResponse> response = deliveryService.getAvailableDeliveries(pageable);

        return ResponseEntity.ok(response);
    }

    @PreAuthorize("hasRole('RIDER')")
    @GetMapping("/delivery/my")
    public ResponseEntity<Page<DeliveryResponse>> getMyAssignedDeliveries(@AuthenticationPrincipal UserDetailsImpl userDetails, @PageableDefault(size = 10) Pageable pageable) {

        Rider rider = riderRepository.findById(userDetails.getUser().getId())
                .orElseThrow(() -> new EntityNotFoundException("라이더를 찾을 수 없습니다."));;

        Page<DeliveryResponse> response = deliveryService.getMyAssignedDeliveries(rider, pageable);

        return ResponseEntity.ok(response);
    }

    @PreAuthorize("hasRole('STORE_OWNER')")
    @GetMapping("/delivery/requested")
    public ResponseEntity<Page<DeliveryResponse>> getMyDeliveryInfo(@AuthenticationPrincipal UserDetailsImpl userDetails, @PageableDefault(size = 10) Pageable pageable) {

        Page<DeliveryResponse> deliveries = deliveryService.getMyDeliveryInfo(userDetails.getUser(),pageable);
        
        return ResponseEntity.ok(deliveries);
    }

    @GetMapping("/delivery/{id}")
    public ResponseEntity<DeliveryResponse> getDeliveryDetailInfo(@PathVariable Long id, @AuthenticationPrincipal UserDetailsImpl userDetails) {

        DeliveryResponse deliveryDetail = deliveryService.getDeliveryDetail(id,userDetails.getUser());

        return ResponseEntity.ok(deliveryDetail);
    }

    @PreAuthorize("hasRole('RIDER')")
    @PatchMapping("/delivery/{id}/assign")
    public ResponseEntity<DeliveryResponse> assignDelivery(@PathVariable Long id, @AuthenticationPrincipal UserDetailsImpl userDetails){

        User riderUser = userDetails.getUser();

        Rider rider = riderRepository.findById(riderUser.getId())
                .orElseThrow(() -> new EntityNotFoundException("라이더를 찾을 수 없습니다."));

        DeliveryResponse response = deliveryService.assignDelivery(id, rider);

        return ResponseEntity.ok(response);
    }

    @PreAuthorize("hasRole('RIDER')")
    @PatchMapping("/delivery/{id}/status")
    public ResponseEntity<DeliveryResponse> changeStatus(@PathVariable Long id, @RequestParam  DeliveryStatus status, @AuthenticationPrincipal UserDetailsImpl userDetails){

        Rider rider = riderRepository.findById(userDetails.getUser().getId())
                .orElseThrow(() -> new EntityNotFoundException("라이더를 찾을 수 없습니다."));

        DeliveryResponse response = deliveryService.changeStatus(id,rider,status);

        return ResponseEntity.ok(response);
    }

    @PreAuthorize("hasRole('RIDER')")
    @GetMapping("/delivery/{id}/location")
    public ResponseEntity<RiderLocationResponse> getRiderLocation(@PathVariable Long id, @AuthenticationPrincipal UserDetailsImpl userDetails){

        RiderLocationResponse response = deliveryService.getRiderLocation(id,userDetails.getUser());

        return ResponseEntity.ok(response);
    }

    @PreAuthorize("hasRole('RIDER')")
    @PatchMapping("/deliveries/{deliveryId}/fail")
    public ResponseEntity<Void> failDelivery(@PathVariable Long deliveryId, @Valid @RequestBody DeliveryFailRequest request, @AuthenticationPrincipal UserDetailsImpl userDetails) {

        deliveryService.failDelivery(deliveryId, request, userDetails.getUser());

        return ResponseEntity.ok().build();
    }
}
