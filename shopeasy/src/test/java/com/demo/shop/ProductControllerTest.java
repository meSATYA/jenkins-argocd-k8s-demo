package com.demo.shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

class ProductControllerTest {
    @Test
    void shouldReturnProducts() {
        assertEquals(4, new ProductController().products().size());
    }
}
