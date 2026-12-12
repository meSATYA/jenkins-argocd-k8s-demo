package com.demo.shop;

import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ProductController {

    @GetMapping("/api/products")
    public List<Map<String, Object>> products() {
        return List.of(
            Map.of("name", "Wireless Headphones", "price", 1999),
            Map.of("name", "Running Shoes", "price", 2999),
            Map.of("name", "Backpack", "price", 1499),
            Map.of("name", "Iphone 17", "price", 219999)
        );
    }
}
