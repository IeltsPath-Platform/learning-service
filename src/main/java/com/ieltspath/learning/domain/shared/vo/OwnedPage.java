package com.ieltspath.learning.domain.shared.vo;

import java.util.List;

public record OwnedPage<T>(List<T> items, long total) {
}
