package com.dokadako.booking.common;

import java.util.Map;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

public final class PageRequests {

    private static final String ID = "id";

    private PageRequests() {
    }

    /**
     * Checks the client's paging and sorting and turns them into a request for the repository:
     * <ul>
     *   <li>the page must not start beyond row {@code Integer.MAX_VALUE}: Spring Data passes the offset
     *       (page × size) to JPA's {@code setFirstResult(int)}, which cannot take a larger one;</li>
     *   <li>sort fields (API names) are translated into entity properties and anything else is rejected,
     *       so clients cannot sort by internal fields such as {@code user.passwordHash};</li>
     *   <li>the id is added as a final sort key: without a unique key, rows with equal values may move
     *       between pages and be returned twice or skipped.</li>
     * </ul>
     *
     * @param sortableFields API field name to entity property path
     */
    public static Pageable validated(Pageable pageable, Map<String, String> sortableFields) {
        if (pageable.getOffset() > Integer.MAX_VALUE) {
            throw new BadRequestException("Page number is too large");
        }
        Sort sort = Sort.unsorted();
        for (Sort.Order order : pageable.getSort()) {
            String property = sortableFields.get(order.getProperty());
            if (property == null) {
                throw new BadRequestException("Unknown sort property '%s'".formatted(order.getProperty()));
            }
            sort = sort.and(Sort.by(order.withProperty(property)));
        }
        if (sort.getOrderFor(ID) == null) {
            sort = sort.and(Sort.by(ID));
        }
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort);
    }
}
