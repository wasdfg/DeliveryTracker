package com.example.deliverytracker.delivery.service;

import com.example.deliverytracker.delivery.dto.DeliveryFailRequest;
import com.example.deliverytracker.delivery.dto.DeliveryRequest;
import com.example.deliverytracker.delivery.dto.DeliveryResponse;
import com.example.deliverytracker.delivery.entity.Delivery;
import com.example.deliverytracker.delivery.entity.DeliveryStatus;
import com.example.deliverytracker.delivery.repository.DeliveryRepository;
import com.example.deliverytracker.notification.entity.NotificationType;
import com.example.deliverytracker.notification.service.NotificationService;
import com.example.deliverytracker.order.entity.Order;
import com.example.deliverytracker.order.repository.OrderRepository;
import com.example.deliverytracker.order.service.OrderService;
import com.example.deliverytracker.redis.RedisPublisher;
import com.example.deliverytracker.redis.dto.DeliveryStartedEvent;
import com.example.deliverytracker.rider.dto.RiderLocationResponse;
import com.example.deliverytracker.rider.entity.Rider;
import com.example.deliverytracker.rider.repository.RiderRepository;
import com.example.deliverytracker.user.entity.User;
import jakarta.persistence.EntityNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.security.access.AccessDeniedException;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Slf4j //로그용
@RequiredArgsConstructor
@Service
public class DeliveryService {

    private final DeliveryRepository deliveryRepository;

    private final OrderRepository orderRepository;

    private final RiderRepository riderRepository;

    private final RedisPublisher redisPublisher;

    private final NotificationService notificationService;

    @Transactional
    public DeliveryResponse requestDelivery(Long orderId,DeliveryRequest requestDto, User user) {

        if (user.getRole() != User.Role.STORE_OWNER) {
            throw new AccessDeniedException("가게 주인만 배달을 요청할 수 있습니다.");
        }

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new EntityNotFoundException("배달을 요청할 주문이 없습니다."));

        // 본인 가게의 주문인지 확인
        if (!order.getStore().getOwner().getId().equals(user.getId())) {
            throw new AccessDeniedException("본인 가게의 주문만 배달 요청할 수 있습니다.");
        }

        // 가게에서 준비 완료한 주문만 배달 요청 가능
        if (order.getStatus() != Order.Status.READY_FOR_PICKUP) {
            throw new IllegalStateException("준비 완료된 주문만 배달 요청할 수 있습니다.");
        }

        // 기존 배달 생성 여부 확인
        if (deliveryRepository.existsByOrder_Id(orderId)) {
            throw new IllegalStateException("이미 배달이 요청된 주문입니다.");
        }

        Delivery delivery = Delivery.builder()
                .order(order)
                .receiverName(requestDto.getReceiverName())
                .receiverAddress(requestDto.getReceiverAddress())
                .receiverPhone(requestDto.getReceiverPhone())
                .itemDescription(requestDto.getItemDescription())
                .status(DeliveryStatus.WAITING)
                .requester(user)
                .build();

        Delivery savedDelivery = deliveryRepository.save(delivery);
        log.info("New delivery request created for orderId {}: deliveryId {}", orderId, delivery.getId());

        return DeliveryResponse.from(savedDelivery);
    }

    public Page<DeliveryResponse> getMyDeliveryInfo(User user, Pageable pageable){

        if (user.getRole().equals(User.Role.ADMIN)) {
            return Page.empty();
        }

        Page<Delivery> deliveries = this.deliveryRepository.findByRequesterId(user.getId(),pageable);

        return deliveries.map(DeliveryResponse::from);
    }

    public Page<DeliveryResponse> getAvailableDeliveries(Pageable pageable){

        Page<Delivery> deliveries = deliveryRepository.findByStatusAndRiderIsNull(pageable);

        return deliveries.map(DeliveryResponse::from);
    }

    public Page<DeliveryResponse> getMyAssignedDeliveries(Rider rider,Pageable pageable){

        Page<Delivery> deliveries = deliveryRepository.findByRiderId(rider.getId(),pageable);

        return deliveries.map(DeliveryResponse::from);
    }

    public DeliveryResponse getDeliveryDetail(Long id, User user){

        Delivery delivery = deliveryRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("해당 배송 정보를 찾을 수 없습니다."));

        boolean isAdmin = user.getRole() == User.Role.ADMIN;

        boolean isOrderOwner = delivery.getOrder().getUser().getId().equals(user.getId());

        boolean isRequester = delivery.getRequester().getId().equals(user.getId());

        boolean isAssignedRider = delivery.getRider() != null && delivery.getRider().getId().equals(user.getId());

        if (!isAdmin && !isOrderOwner && !isRequester && !isAssignedRider) {
            throw new AccessDeniedException("배송 정보를 조회할 권한이 없습니다.");
        }


        return DeliveryResponse.from(delivery);
    }

    @Transactional
    public DeliveryResponse assignDelivery(Long deliveryId, Rider rider){

        // 1. Rider 락 획득
        Rider lockedRider = riderRepository.findByIdForUpdate(rider.getId())
                .orElseThrow(() -> new EntityNotFoundException("라이더 정보를 찾을 수 없습니다."));

        if (lockedRider.getStatus() == Rider.Status.OFFLINE) {
            throw new IllegalStateException("오프라인 상태에서는 배달을 배정받을 수 없습니다.");
        }

        Delivery delivery = deliveryRepository.findByIdForUpdate(deliveryId)
                .orElseThrow(() -> new EntityNotFoundException("배송을 찾을 수 없습니다."));

        if (delivery.getStatus() != DeliveryStatus.WAITING || delivery.getRider() != null) {
            throw new AlreadyAssignedException("이미 다른 라이더가 접수한 주문입니다.");
        }

        delivery.assignRider(rider);

        notificationService.createNotification(delivery.getOrder().getStore().getOwner().getId(), NotificationType.DELIVERY_ASSIGNED,"라이더가 배정되었습니다. 배달번호: " + deliveryId,"/delivery/" + deliveryId+"/assign",deliveryId,rider.getId());

        return DeliveryResponse.from(delivery);
    }

    @Transactional
    public DeliveryResponse changeStatus(Long deliveryId, Rider riderUser, DeliveryStatus status) {

        Rider lockedRider = riderRepository.findByIdForUpdate(riderUser.getId())
                .orElseThrow(() -> new EntityNotFoundException("라이더 정보를 찾을 수 없습니다."));


        Delivery delivery = deliveryRepository.findByIdForUpdate(deliveryId)
                .orElseThrow(() -> new EntityNotFoundException("배달 정보를 찾을 수 없습니다."));

        if (delivery.getRider() == null || !delivery.getRider().getId().equals(lockedRider.getId())) {
            throw new AccessDeniedException("해당 배송은 로그인한 라이더의 것이 아닙니다.");
        }

        // FAILED는 failDelivery에서만 처리
        if (status == null || status == DeliveryStatus.FAILED) {
            throw new IllegalArgumentException("변경할 수 없는 배달 상태입니다.");
        }

        if (!status.canUpdateByRider()) {
            throw new IllegalArgumentException("라이더가 변경할 수 없는 상태입니다.");
        }

        if (!delivery.getStatus().canTransitionTo(status)){
            throw new IllegalArgumentException("잘못된 배달 상태 변경입니다. " + delivery.getStatus() + " -> " + status);
        }

        delivery.updateStatus(status);

        Order order = delivery.getOrder();

        if(status.equals(DeliveryStatus.PICKED_UP)){

            DeliveryStartedEvent event = new DeliveryStartedEvent(order.getId(), order.getUser().getId(), riderUser.getUser().getNickname());

            notificationService.createNotification(delivery.getOrder().getUser().getId(), NotificationType.DELIVERY_STARTED,"라이더가 배달을 시작하였습니다. 배달번호: " + deliveryId,"/orders/" + order.getId(),deliveryId,riderUser.getId());

            redisPublisher.publish("order-channel", event);
        }

        if(status.equals(DeliveryStatus.DELIVERED)){

            order.changeStatus(Order.Status.COMPLETED);

            updateRiderStatus(delivery.getRider());

            notificationService.createNotification(delivery.getOrder().getUser().getId(), NotificationType.DELIVERY_COMPLETED,"배달이 완료되었습니다. 배달번호: " + deliveryId,"/orders/" + delivery.getOrder().getId(),deliveryId,riderUser.getId());
        }

        return DeliveryResponse.from(delivery);
    }

    public static class AlreadyAssignedException extends RuntimeException {
        public AlreadyAssignedException(String message) {
            super(message);
        }
    }

    public RiderLocationResponse getRiderLocation(Long deliveryId, User user){
        Delivery delivery = deliveryRepository.findById(deliveryId)
                .orElseThrow(() -> new EntityNotFoundException("배송을 찾을 수 없습니다."));

        if(!DeliveryStatus.DELIVERING.equals(delivery.getStatus())){
            throw new IllegalArgumentException("해당 상태에서는 확인하실 수 없습니다.");
        }

        if(!Objects.equals(user.getId(), delivery.getOrder().getUser().getId())){
            throw new AccessDeniedException("주문자만 위치정보를 확인하실 수 있습니다.");
        }

        Rider rider = delivery.getRider();

        if (rider == null) {
            throw new EntityNotFoundException("배정된 라이더가 없습니다.");
        }

        return new RiderLocationResponse(rider.getLatitude(), rider.getLongitude());
    }

    @Transactional
    public void failDelivery(Long deliveryId, DeliveryFailRequest request, User user) {

        Rider lockedRider = riderRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new EntityNotFoundException("라이더 정보를 찾을 수 없습니다."));

        Delivery delivery = deliveryRepository.findByIdForUpdate(deliveryId)
                .orElseThrow(() -> new EntityNotFoundException("배송을 찾을 수 없습니다."));

        if (delivery.getRider() == null || !delivery.getRider().getUser().getId().equals(user.getId())) {
            throw new AccessDeniedException("본인에게 배정된 배송만 실패 처리할 수 있습니다.");
        }

        if (!DeliveryStatus.PICKED_UP.equals(delivery.getStatus()) && !DeliveryStatus.DELIVERING.equals(delivery.getStatus())) {
            throw new IllegalStateException("현재 상태에서는 배송 실패 처리를 할 수 없습니다.");
        }

        delivery.fail(request.getReason());

        updateRiderStatus(lockedRider);
    }

    private void updateRiderStatus(Rider rider) {

        if (rider.getStatus() == Rider.Status.OFFLINE) {
            return;
        }

        boolean hasActiveDelivery = deliveryRepository.existsByRiderIdAndStatusIn(rider.getId(),
                        List.of(
                                DeliveryStatus.ASSIGNED,
                                DeliveryStatus.PICKED_UP,
                                DeliveryStatus.DELIVERING
                        )
                );

        if (hasActiveDelivery) {
            rider.changeStatus(Rider.Status.BUSY);
        } else {
            rider.changeStatus(Rider.Status.AVAILABLE);
        }
    }
}
