package com.example.deliverytracker.store.service;

import com.example.deliverytracker.store.dto.ProductRequest;
import com.example.deliverytracker.store.dto.ProductResponse;
import com.example.deliverytracker.store.dto.ProductUpdateRequest;
import com.example.deliverytracker.store.entity.Option;
import com.example.deliverytracker.store.entity.OptionGroup;
import com.example.deliverytracker.store.entity.Product;
import com.example.deliverytracker.store.entity.ProductCategory;
import com.example.deliverytracker.store.entity.Store;
import com.example.deliverytracker.store.repository.ProductRepository;
import com.example.deliverytracker.store.repository.StoreRepository;
import com.example.deliverytracker.user.entity.User;
import com.example.deliverytracker.image.service.ImageService;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;

@Slf4j
@Service
@RequiredArgsConstructor
public class ProductService {

    private final StoreRepository storeRepository;

    private final ProductRepository productRepository;

    private final ImageService imageService;
    
    @Transactional
    public void registProduct(Long storeId, ProductRequest productRequest, User user, MultipartFile imageFile){

        Store store = this.storeRepository.findById(storeId)
                .orElseThrow(() -> new EntityNotFoundException("가게 정보가 없습니다."));

        if (!store.getOwner().getId().equals(user.getId())) {
            throw new AccessDeniedException("상품을 등록할 권한이 없습니다.");
        }

        ProductCategory category = ProductCategory.valueOf(productRequest.getCategory().toUpperCase());

        String imageUrl = null;

        if (imageFile != null && !imageFile.isEmpty()) {
            try {
                imageUrl = imageService.upload(imageFile);
            } catch (IOException e) {
                throw new RuntimeException("이미지 업로드에 실패했습니다.", e);
            }
        }

        Product product = Product.builder()
                .price(productRequest.getPrice())
                .stock(productRequest.getStock())
                .name(productRequest.getName())
                .category(category)
                .description(productRequest.getDescription())
                .imageUrl(imageUrl)
                .isAvailable(true)
                .store(store)
                .build();

        if (productRequest.getOptionGroups() != null) {
            for (ProductRequest.OptionGroupRequest groupDto : productRequest.getOptionGroups()) {
                OptionGroup group = OptionGroup.builder()
                        .product(product)
                        .name(groupDto.getName())
                        .isRequired(groupDto.isRequired())
                        .build();

                for (ProductRequest.OptionRequest optDto : groupDto.getOptions()) {
                    Option option = Option.builder()
                            .optionGroup(group)
                            .name(optDto.getName())
                            .additionalPrice(BigDecimal.valueOf(optDto.getAdditionalPrice()))
                            .build();
                    group.getOptions().add(option);
                }
                product.getOptionGroups().add(group);
            }
        }

        productRepository.save(product);
    }

    public Page<ProductResponse> getProductList(Long storeId, Pageable pageable){

        Page<Product> productList = this.productRepository.findVisiblePageByStoreId(storeId,pageable);

        return productList.map(ProductResponse::from);
    }

    @Transactional
    public void changeProductInfo(Long productId, ProductUpdateRequest productRequest, User user,MultipartFile imageFile){

        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new EntityNotFoundException("물품 정보가 없습니다."));

        if (product.isDelete()) {
            throw new IllegalStateException("삭제된 상품은 수정할 수 없습니다.");
        }
        
        if(!product.getStore().getOwner().getId().equals(user.getId())){
            throw new AccessDeniedException("상품은 점장만 등록 할 수 있습니다.");
        }

        String newImageUrl = productRequest.getImageUrl();

        if (imageFile != null && !imageFile.isEmpty()) {
            try {

                if (product.getImageUrl() != null) {
                    imageService.delete(product.getImageUrl());
                }

                newImageUrl = imageService.upload(imageFile);
            } catch (IOException e) {
                throw new RuntimeException("이미지 수정에 실패했습니다.", e);
            }
        }
        else if (productRequest.getDeleteImage() != null && productRequest.getDeleteImage()) {
            if (product.getImageUrl() != null) {
                imageService.delete(product.getImageUrl());
            }

            newImageUrl = null;
        }

        product.updateInfo(productRequest,newImageUrl);

    }

    @Transactional
    public void deleteProduct(Long productId, User user){

        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new EntityNotFoundException("물품 정보가 없습니다."));

        if (!product.getStore().getOwner().getId().equals(user.getId())) {
            throw new AccessDeniedException("상품은 점장만 삭제 할 수 있습니다.");
        }

        if (product.isDelete()) {
            throw new IllegalStateException("이미 삭제된 상품입니다.");
        }

        imageService.delete(product.getImageUrl());

        product.delete();
    }

    @Transactional(readOnly = true)
    public void validateProductAvailability(Product product, Integer quantity) {

        if (quantity == null || quantity <= 0) {
            throw new IllegalArgumentException("상품 수량은 1개 이상이어야 합니다.");
        }

        if (product.isDelete()) {
            throw new IllegalStateException("삭제된 상품입니다.");
        }

        if (!product.isAvailable()) {
            throw new IllegalStateException(product.getName() + " 상품은 현재 품절 상태입니다.");
        }

        Integer stock = product.getStock();

        if (stock != null && stock < quantity) {
            throw new IllegalStateException(
                    product.getName() + " 상품의 재고가 부족합니다."
            );
        }
    }

    @Transactional
    public boolean toggleProductStatus(Long productId, User user) {

        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new EntityNotFoundException("상품을 찾을 수 없습니다."));

        if (!product.getStore().getOwner().getId().equals(user.getId())) {
            throw new AccessDeniedException("상품 판매 상태를 변경할 권한이 없습니다.");
        }

        if (product.isDelete()) {
            throw new IllegalStateException("삭제된 상품은 판매 상태를 변경할 수 없습니다.");
        }

        product.toggleAvailability();

        return product.isAvailable();
    }
}
