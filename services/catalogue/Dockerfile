FROM rust:1
WORKDIR /app
COPY . .
RUN cargo build --release
ENV LOG_FORMAT=json
CMD ["./target/release/catalogue"]