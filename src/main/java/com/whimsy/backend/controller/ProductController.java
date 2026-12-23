package com.whimsy.backend.controller;

import com.whimsy.backend.entity.Product;
import com.whimsy.backend.repository.ProductRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/products")
public class ProductController {

    private final ProductRepository productRepository;

    public ProductController(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    @GetMapping("/test")
    public String testProducts() {
        return "Whimsy Products API is working!";
    }

    @GetMapping
    public List<Product> getAllProducts(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String sort) {

        List<Product> products = productRepository.findAll();

        // Filter products by category
        if (category != null && !category.isBlank()) {
            products = products.stream()
                    .filter(p -> p.getCategory() != null
                            && p.getCategory().toString()
                                .equalsIgnoreCase(category))
                    .collect(Collectors.toList());
        }

        // Search products by name
        if (search != null && !search.isBlank()) {
            String keyword = search.toLowerCase();

            products = products.stream()
                    .filter(p -> p.getName() != null
                            && p.getName().toLowerCase()
                                .contains(keyword))
                    .collect(Collectors.toList());
        }

        // Sort products by price
        if ("price_asc".equalsIgnoreCase(sort)) {
            products.sort((a, b) ->
                    a.getPrice().compareTo(b.getPrice()));
        } else if ("price_desc".equalsIgnoreCase(sort)) {
            products.sort((a, b) ->
                    b.getPrice().compareTo(a.getPrice()));
        }

        return products;
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> getProductById(@PathVariable Long id) {
        Product product = productRepository.findById(id).orElse(null);
        if (product == null) {
            return error(HttpStatus.NOT_FOUND, "Product not found.");
        }
        return ResponseEntity.ok(product);
    }

    @PostMapping
    @PreAuthorize("hasRole('OWNER')")
    public ResponseEntity<?> addProduct(@RequestBody Product product) {
        String validationError = validateProduct(product);
        if (validationError != null) {
            return error(HttpStatus.BAD_REQUEST, validationError);
        }

        Product created = new Product();
        applyProductFields(created, product);
        return ResponseEntity.ok(productRepository.save(created));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('OWNER')")
    public ResponseEntity<?> updateProduct(
            @PathVariable Long id,
            @RequestBody Product product) {
        Product existing = productRepository.findById(id).orElse(null);
        if (existing == null) {
            return error(HttpStatus.NOT_FOUND, "Product not found.");
        }

        String validationError = validateProduct(product);
        if (validationError != null) {
            return error(HttpStatus.BAD_REQUEST, validationError);
        }

        applyProductFields(existing, product);
        return ResponseEntity.ok(productRepository.save(existing));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('OWNER')")
    public ResponseEntity<?> deleteProduct(@PathVariable Long id) {
        Product existing = productRepository.findById(id).orElse(null);
        if (existing == null) {
            return error(HttpStatus.NOT_FOUND, "Product not found.");
        }

        productRepository.delete(existing);
        return ResponseEntity.noContent().build();
    }

    private String validateProduct(Product product) {
        if (product == null) {
            return "Product details are required.";
        }
        if (product.getName() == null || product.getName().trim().isEmpty()) {
            return "Product name is required.";
        }
        if (product.getCategory() == null || product.getCategory().trim().isEmpty()) {
            return "Product category is required.";
        }
        if (product.getPrice() == null
                || product.getPrice().compareTo(BigDecimal.ZERO) <= 0) {
            return "Product price must be greater than zero.";
        }
        if (product.getStock() < 0) {
            return "Product stock cannot be negative.";
        }
        return null;
    }

    private void applyProductFields(Product target, Product source) {
        target.setName(source.getName().trim());
        target.setDescription(source.getDescription() == null
                ? ""
                : source.getDescription().trim());
        target.setPrice(source.getPrice());
        target.setCategory(source.getCategory().trim());
        target.setStock(source.getStock());
        target.setImageUrl(source.getImageUrl() == null || source.getImageUrl().trim().isEmpty()
                ? null
                : source.getImageUrl().trim());
    }

    private ResponseEntity<Map<String, String>> error(
            HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .body(Map.of("message", message));
    }
}
