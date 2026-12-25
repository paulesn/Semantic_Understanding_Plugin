package com.example.pipelines;

class Reports {

    // Orders customers by name, then by age
    private static final Comparator<Customer> ORDER = Comparator
            .comparing(Customer::name)
            .thenComparing(Customer::age);

    List<String> topCustomers(List<Order> orders) {
        // Best paying customers first
        return orders.stream()
                .filter(order -> order.total() > 100) // skip small orders
                .sorted(Comparator.comparing(Order::total).reversed())
                .map(Order::customer)
                .collect(Collectors.toList());
    }

    Optional<Order> discounted(long id) {
        return repository.findById(id).map(order -> {
            // Loyal customers pay less
            order.applyDiscount(0.1);
            return order;
        });
    }

    CompletableFuture<Report> loadAsync(String id) {
        return CompletableFuture.supplyAsync(() -> fetch(id))
                .thenApply(raw -> {
                    log.info("loaded");
                    return parse(raw);
                }).exceptionally(error -> {
                    // Fall back to an empty report
                    return Report.EMPTY;
                });
    }

    HttpRequest request(URI uri) {
        return HttpRequest.newBuilder(uri)
                .header("Accept", "application/json")
                .timeout(Duration.ofSeconds(5))
                .build();
    }

    void start(Executor executor) {
        // Refresh in the background
        executor.execute(() -> {
            refresh();
        });

        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                refresh();
            }
        });

        register((key, value) -> {
            store(key, value);
        }, () -> {
            clear();
        });

        this.settings.view()
                .root.child("a")
                .show();
        log.atInfo().log(
                "started");
    }
}
