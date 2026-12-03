package com.mahasbr.repository;

import org.springframework.data.jpa.domain.Specification;
import org.springframework.util.StringUtils;

import com.mahasbr.entity.User;

import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;

/**
 * Search rules for the user list. Kept apart from {@link UserRepository} so new filters can be added here
 * without touching the repository or the service.
 */
public final class UserSpecifications {

    private UserSpecifications() {
    }

    /**
     * Users whose username, email, full name or office name contains the text (case-insensitive).
     * A blank text matches everyone. The profile is joined with LEFT, so users without a profile still appear.
     */
    public static Specification<User> matchesSearch(String searchText) {
        if (!StringUtils.hasText(searchText)) {
            return Specification.where(null);
        }

        String pattern = "%" + escapeLike(searchText.trim().toLowerCase()) + "%";
        return (root, query, cb) -> {
            var profile = root.join("userProfile", JoinType.LEFT);
            Predicate[] anyField = {
                    cb.like(cb.lower(root.get("username")), pattern, '\\'),
                    cb.like(cb.lower(root.get("email")), pattern, '\\'),
                    cb.like(cb.lower(profile.get("fullName")), pattern, '\\'),
                    cb.like(cb.lower(profile.get("officeName")), pattern, '\\')
            };
            return cb.or(anyField);
        };
    }

    /** Stops a typed % or _ from acting as a wildcard. */
    private static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
