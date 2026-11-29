/// Returns `value + 1`, or `None` on overflow.
pub fn increment(value: i64) -> Option<i64> {
    value.checked_add(1)
}

// Milestone 3: unit tests of the pure logic.
#[cfg(test)]
mod tests {
    use super::increment;

    #[test]
    fn a_number_is_incremented_by_one() {
        assert_eq!(increment(41), Some(42));
    }

    #[test]
    fn the_largest_number_cannot_be_incremented() {
        assert_eq!(increment(i64::MAX), None);
    }
}
