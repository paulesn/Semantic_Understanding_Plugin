'use strict';

const express = require('express');
const app = express();

/**
 * Checks the bearer token.
 *
 * @param {import('express').Request} req
 * @param {{ status: Function }} res - Response of the current request
 * @param {Function} next
 * @returns {void}
 */
exports.authenticate = function (req, res, next) {
    if (!req.headers.authorization) {
        return res.status(401).end();
    }
    next();
};

// Health check for the load balancer
app.get('/health', (req, res) => {
    res.send('ok');
});

app.post('/orders', authenticate, async (req, res, next) => {
    // Totals are recomputed on the server
    const order = await createOrder(req.body);
    res.json(order);
}, function onError(error, req, res, next) {
    res.status(500).end();
});

function Queue(size) {
    this.size = size;
    this.onDrain = () => {
        this.size = 0;
    };
}

Queue.prototype.push = function (item) {
    this.items.push(item);
};

Queue.create = async ({ size, name, retries }, { logger = console, clock }) => {
    return new Queue(size);
};

(async () => {
    await listen(app);
})();

module.exports = {
    app,
    Queue,
    port: process.env.PORT,
    host: '0.0.0.0',
};
