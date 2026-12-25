//! The last frame on each display owns its working set. The remainder of
//! the texture budget keeps recently visited pages and predictive artwork.
use super::Bitmap;
use crate::{
    library::browser::Browser,
    ui::{Image, Size, preload::Plan},
};
use indexmap::{IndexMap, IndexSet};
use jni::objects::Global;
use std::collections::HashMap;
pub struct Texture {
    pub bitmap: Global<Bitmap<'static>>,
    pub size: Size,
    pub(in crate::android) bytes: usize,
}
struct Item {
    texture: Option<Texture>,
    seen: [u64; 2],
}
impl Item {
    fn bytes(&self) -> usize {
        self.texture.as_ref().map_or(0, |t| t.bytes)
    }
}
pub struct Cache {
    items: IndexMap<Image, Item>,
    needed: [IndexSet<Image>; 2],
    slot: usize,
    frames: [u64; 2],
    preview: IndexSet<Image>,
    plan: Option<Plan>,
    // Invalidated jobs keep their slot until the worker actually returns.
    loading: HashMap<u64, Option<Image>>,
    generation: u64,
    used: usize,
    budget: usize,
}
impl Cache {
    pub fn new(budget: usize) -> Self {
        Self {
            items: IndexMap::new(),
            needed: Default::default(),
            slot: 0,
            frames: [1; 2],
            preview: IndexSet::new(),
            plan: None,
            loading: HashMap::new(),
            generation: 0,
            used: 0,
            budget,
        }
    }
    pub fn peek(&self, image: &Image) -> Option<&Texture> {
        self.items.get(image)?.texture.as_ref()
    }
    pub fn get(&mut self, image: &Image) -> Option<&Texture> {
        if let Some(item) = self.items.get_mut(image) {
            item.seen[self.slot] = self.frames[self.slot];
            return item.texture.as_ref();
        }
        self.needed[self.slot].insert(image.clone());
        None
    }
    pub fn failed(&self, image: &Image) -> bool {
        self.items.get(image).is_some_and(|t| t.texture.is_none())
    }
    pub fn begin_frame(&mut self, slot: usize) {
        self.slot = slot;
        self.frames[slot] = self.frames[0].max(self.frames[1]) + 1;
        self.needed[slot].clear();
    }
    pub fn prepare(&mut self, plan: Option<Plan>, b: &Browser) {
        if self.plan != plan {
            self.plan = plan;
            self.preview.clear();
            if let Some(p) = plan {
                self.preview.extend(p.images(b));
            }
        }
    }
    pub fn next(&mut self) -> Option<(u64, Image)> {
        // A short queue bounds work left behind a fast swipe.
        if self.loading.len() >= 3 {
            return None;
        }
        let visible = self
            .needed
            .iter()
            .flatten()
            .find(|k| !self.loading.values().any(|v| v.as_ref() == Some(*k)));
        let image = if let Some(image) = visible {
            self.preview.shift_remove(image);
            image.clone()
        } else {
            if !self.loading.is_empty() || self.used >= self.budget {
                return None;
            }
            loop {
                let image = self.preview.shift_remove_index(0)?;
                if !self.items.contains_key(&image) {
                    break image;
                }
            }
        };
        self.generation = self.generation.wrapping_add(1);
        self.loading.insert(self.generation, Some(image.clone()));
        Some((self.generation, image))
    }
    pub fn rejected(&mut self, generation: u64) {
        self.loading.remove(&generation);
    }
    pub fn finish_frame(&mut self) {
        self.prune(self.budget);
    }
    pub fn put(
        &mut self,
        generation: u64,
        image: Image,
        texture: Option<Texture>,
    ) -> Option<[bool; 2]> {
        if self.loading.remove(&generation)?? != image {
            return None;
        }
        let redraw = self
            .needed
            .each_mut()
            .map(|pending| pending.shift_remove(&image));
        // A speculative result may have become visible while it was decoding.
        let seen = std::array::from_fn(|i| {
            if redraw[i] {
                self.frames[i]
            } else {
                self.frames[i] - 1
            }
        });
        let item = Item { texture, seen };
        self.used += item.bytes();
        self.items.insert(image, item);
        self.prune(self.budget);
        Some(redraw)
    }
    pub fn prune(&mut self, budget: usize) {
        while self.used > budget || self.items.len() > 1024 {
            let candidate = self
                .items
                .values()
                .enumerate()
                .filter(|(_, item)| {
                    item.seen[0] != self.frames[0] && item.seen[1] != self.frames[1]
                })
                .min_by_key(|(_, item)| item.seen[0].max(item.seen[1]));
            let Some((index, _)) = candidate else { break };
            if let Some((_, item)) = self.items.swap_remove_index(index) {
                self.used -= item.bytes();
            }
        }
    }
    pub fn forget(&mut self, path: &std::path::Path) {
        let keep = |image: &Image| match image {
            Image::File(p, _) | Image::Cover(p, _) | Image::Blur(p) => p != path,
            _ => true,
        };
        for request in self.loading.values_mut() {
            if request.as_ref().is_some_and(|image| !keep(image)) {
                *request = None;
            }
        }
        for pending in &mut self.needed {
            pending.retain(keep);
        }
        self.preview.retain(keep);
        self.items.retain(|image, _| keep(image));
        self.used = self.items.values().map(Item::bytes).sum();
    }
    pub fn clear(&mut self) {
        self.plan = None;
        self.preview.clear();
        self.begin_frame(1);
        self.begin_frame(0);
        for request in self.loading.values_mut() {
            *request = None;
        }
        self.items.retain(|k, _| {
            matches!(
                k,
                Image::Glyph(_) | Image::Portrait(_) | Image::Surface { .. }
            )
        });
        self.used = self.items.values().map(Item::bytes).sum();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn an_exhausted_budget_only_dispatches_visible_work() {
        let mut cache = Cache::new(0);
        let image = Image::Cover("next.png".into(), 192);
        cache.preview.insert(image.clone());
        assert!(cache.next().is_none());
        cache.get(&image);
        assert_eq!(cache.next().unwrap().1, image);
    }
    #[test]
    fn only_visible_requests_are_dispatched_and_a_replacement_wins() {
        let mut c = Cache::new(1024);
        let cover = Image::Cover("new.png".into(), 192);
        c.get(&Image::Cover("previous.png".into(), 192));
        c.begin_frame(0);
        for _ in 0..5 {
            c.get(&cover);
        }
        let (old, key) = c.next().unwrap();
        assert_eq!(key, cover);
        assert!(c.next().is_none());
        c.forget("new.png".as_ref());
        c.get(&cover);
        let (current, key) = c.next().unwrap();
        assert_eq!(c.put(old, key.clone(), None), None);
        assert!(!c.failed(&key));
        assert_eq!(c.put(current, key.clone(), None), Some([true, false]));
        assert!(c.failed(&key));
        c.clear();
        assert!(!c.failed(&key));
    }
    #[test]
    fn visible_images_take_priority_over_speculative_loads() {
        let mut c = Cache::new(1024);
        let a = Image::Cover("a".into(), 192);
        let b = Image::Cover("b".into(), 192);
        let d = Image::Cover("d".into(), 192);
        c.preview.extend([a.clone(), b.clone(), d]);
        c.get(&b);
        let (gen_id, visible) = c.next().unwrap();
        assert_eq!(visible, b);
        assert!(c.next().is_none());
        assert_eq!(c.put(gen_id, visible, None), Some([true, false]));
        let (gen_id, future) = c.next().unwrap();
        assert_eq!(future, a);
        assert!(c.next().is_none());
        c.get(&a);
        c.forget("d".as_ref());
        assert_eq!(c.put(gen_id, future, None), Some([true, false]));
        assert!(c.next().is_none());
    }
    #[test]
    fn completion_targets_only_displays_still_waiting_for_the_image() {
        let mut c = Cache::new(1024);
        let shared = Image::Cover("shared".into(), 192);
        let upper = Image::Cover("top".into(), 256);
        let future = Image::Cover("next".into(), 192);
        c.begin_frame(0);
        c.get(&upper);
        c.get(&shared);
        c.begin_frame(1);
        c.get(&shared);
        c.preview.insert(future.clone());
        let (a, first) = c.next().unwrap();
        let (b, second) = c.next().unwrap();
        assert_eq!(first, upper);
        assert_eq!(second, shared);
        assert_eq!(c.put(b, second, None), Some([true, true]));
        c.begin_frame(0);
        assert_eq!(c.put(a, first, None), Some([false, false]));
        let (v, key) = c.next().unwrap();
        assert_eq!(key, future);
        assert_eq!(c.put(v, key, None), Some([false, false]));
        assert!(c.next().is_none());
    }
    #[test]
    fn hiding_the_window_cancels_the_queue_and_rejects_late_artwork() {
        let mut c = Cache::new(1024);
        c.get(&Image::Cover("current".into(), 192));
        let (old, key) = c.next().unwrap();
        c.begin_frame(1);
        c.get(&Image::File("banner".into(), 1536));
        c.preview.insert(Image::Cover("next".into(), 192));
        c.clear();
        assert!(c.next().is_none());
        c.begin_frame(1);
        c.get(&key);
        let (latest, same) = c.next().unwrap();
        assert_eq!(key, same);
        assert_eq!(c.put(old, key, None), None);
        assert_eq!(c.put(latest, same, None), Some([false, true]));
    }
    #[test]
    fn both_visible_frames_survive_eviction_and_a_vacated_slot_can_be_reclaimed() {
        let mut c = Cache::new(1024);
        // Use negative entries to exercise the count limit without Android bitmaps.
        let image = |i| Image::File("test".into(), i);
        for slot in 0..2 {
            c.begin_frame(slot);
            c.get(&image(slot as u16));
            let (id, key) = c.next().unwrap();
            c.put(id, key, None);
        }
        // Slot 0 keeps drawing while slot 1 is static.
        for _ in 0..2 {
            c.begin_frame(0);
            c.get(&image(0));
        }
        c.preview.extend((2..1026).map(image));
        while let Some((id, key)) = c.next() {
            c.put(id, key, None);
        }
        assert_eq!(c.items.len(), 1024);
        assert!(c.failed(&image(0)) && c.failed(&image(1)));
        c.begin_frame(1);
        c.get(&image(1026));
        let (id, key) = c.next().unwrap();
        c.put(id, key, None);
        assert!(c.failed(&image(0)) && !c.failed(&image(1)));
        assert!(c.peek(&image(1100)).is_none());
        assert!(c.next().is_none());
    }
    #[test]
    fn invalidating_artwork_does_not_free_a_busy_decoder() {
        let mut cache = Cache::new(1024);
        let image = Image::Cover("cover.png".into(), 320);
        let mut pending = Vec::new();
        for _ in 0..3 {
            cache.get(&image);
            pending.push(cache.next().unwrap());
            cache.clear();
        }
        cache.get(&image);
        assert!(cache.next().is_none());
        let (id, old) = pending.pop().unwrap();
        assert!(cache.put(id, old, None).is_none());
        let (latest, key) = cache.next().unwrap();
        cache.forget("cover.png".as_ref());
        cache.get(&image);
        assert!(cache.next().is_none());
        assert!(cache.put(latest, key, None).is_none());
        assert_eq!(cache.next().unwrap().1, image);
    }
    #[test]
    fn a_cache_hit_frame_releases_an_overflow_from_the_last_visible_frame() {
        let mut cache = Cache::new(1024);
        // Negative results count toward the entry limit without a platform bitmap.
        let image = |i| Image::File("art".into(), i);
        for i in 0..1025 {
            cache.get(&image(i));
            let (id, key) = cache.next().unwrap();
            cache.put(id, key, None);
        }
        assert_eq!(cache.items.len(), 1025);
        cache.begin_frame(0);
        for i in 1..1025 {
            cache.get(&image(i));
        }
        cache.finish_frame();
        assert!(!cache.failed(&image(0)));
        assert!(cache.failed(&image(1)));
    }

    #[test]
    fn worker_backlog_is_bounded() {
        let mut c = Cache::new(1024);
        for i in 1..40 {
            c.get(&Image::File("art".into(), i));
        }
        let first: Vec<_> = std::iter::from_fn(|| c.next()).collect();
        assert_eq!(first.len(), 3);
        for (version, image) in first {
            assert_eq!(c.put(version, image, None), Some([true, false]));
        }
        assert!(c.next().is_some());
    }
}
