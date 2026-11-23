package com.murasame.service.impl;

import com.murasame.domain.vo.BlogBriefVO;
import java.time.LocalDateTime;

import com.murasame.domain.dto.TagWrapper;

import com.murasame.entity.Blogs;
import com.murasame.entity.Tag;

import com.murasame.mapper.BlogMapper;

import com.murasame.service.BlogService;
import com.murasame.service.TagService;
import com.murasame.util.BlogHtmlUtil;

import jakarta.annotation.Resource;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


import java.util.ArrayList;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class BlogServiceImpl implements BlogService {
	@Resource
	private BlogMapper blogMapper;

	@Resource
	private TagService tagService;

	// 标签名允许：中英文、数字、下划线、空格以及 . + # -
	private static final Pattern TAG_NAME_PATTERN = Pattern.compile("^[\\p{L}\\p{N}_ .+#-]+$");

	@Override
	public String getBlogById_toString(Long id) {
		return blogMapper.getBlogById(id).toString();
	}

	@Override
	public Blogs getBlogById(Long id) {
		return blogMapper.getBlogById(id);
	}

	@Override
	public Blogs getBlogFromBinById(Long id) {
		return blogMapper.getBlogFromBinById(id);
	}

	@Override
	public int publishBlog(Long authorId, String title, String content){ // 发布博文，成功返回博文id，否则返回0
		Blogs blog = new Blogs();
		blog.setU_id(authorId);
		blog.setTitle(title);
		blog.setContent(content);
		return blogMapper.insertBlog(blog) == 1 ? blog.getId().intValue() : 0;
	}

	@Override
	public int publishBlogWithTags(Long authorId, String title, String content, TagWrapper tags, String coverImage) {
		Blogs blog = new Blogs();
		blog.setU_id(authorId);
		blog.setTitle(title);
		blog.setContent(content);
		blog.setT_id(tags);
		// 封面图策略：显式上传的封面优先；其次从 Markdown 正文自动提取第一张图片
		if (coverImage != null && !coverImage.isBlank()) {
			blog.setCover_image(coverImage);
		} else {
			blog.setCover_image(BlogHtmlUtil.extractFirstImage(content));
		}
		return blogMapper.insertBlog(blog) == 1 ? blog.getId().intValue() : 0;
	}

	@Override
	@Transactional
	public int dropBlogToBin(Long id) { // 按id查询要删除的blog，查到则放入回收箱返回1，否则返回0
		Blogs droppingBlog = blogMapper.getBlogById(id);
		if(droppingBlog != null){
			// 删除操作
			blogMapper.deleteBlogById(id);
			blogMapper.dropBlogsToBin(droppingBlog);
			return 1;
		}
		return 0;
	}

	private static <T> List<List<T>> splitList(List<T> list, int size) {    // 自定义List分片函数
		List<List<T>> result = new ArrayList<>();
		for (int i = 0; i < list.size(); i += size) {
			result.add(list.subList(i, Math.min(i + size, list.size())));
		}
		return result;
	}

	@Override
	public int moveAllBlogsToBin(){ // 全体blog缓存后删除，全部移入垃圾箱
		List<Blogs> droppingBlogs = blogMapper.getAllBlogs();
		if (droppingBlogs.isEmpty()) {
			return 0;
		}
		int sum = 0;
		// 每 500 条一批(性能优化)
		for (List<Blogs> batch : splitList(droppingBlogs, 500)) {
			sum += blogMapper.dropAllBlogsToBin(batch);
		}
		blogMapper.removeAllBlogs();
		return sum;
	}

	@Override
	@Transactional
	public int recoverBlogFromBin(Long id) {
		Blogs recoveringBlog = blogMapper.getBlogFromBinById(id);
		if(recoveringBlog != null){
			// 先删除回收箱再返回正文（INSERT 显式写入原 id，保证评论/点赞/阅读量关联不丢失）
			blogMapper.removeBlogFromBin(id);
			blogMapper.recoverBlogFromBin(recoveringBlog);
			return 1;
		}
		return 0;
	}

	@Override
	public int updateBlog(Long id, String title, String content){
		// 保持原封面不变
		Blogs existing = blogMapper.getBlogById(id);
		String existingCover = existing != null ? existing.getCover_image() : null;
		return blogMapper.editBlog(id, title, content, existingCover);
	}

	@Override
	public int updateBlogWithTags(Long id, String title, String content, TagWrapper tags, String coverImage) {
		// 封面处理：null=保留原值，空串=清除封面，非空=设置新值
		String effectiveCover;
		if (coverImage == null) {
			Blogs existing = blogMapper.getBlogById(id);
			effectiveCover = existing != null ? existing.getCover_image() : null;
		} else if (coverImage.isBlank()) {
			effectiveCover = null;
		} else {
			effectiveCover = coverImage;
		}
		int result = blogMapper.editBlog(id, title, content, effectiveCover);
		if (result > 0 && tags != null) {
			blogMapper.updateBlogTags(id, tags);
		}
		return result;
	}

	@Override
	@Transactional
	public int publishBlogWithTagInput(Long authorId, String title, String content, String tagIds, String newTagNames, String coverImage) {
		TagWrapper tagWrapper = buildTagWrapper(tagIds, newTagNames);
		Blogs blog = new Blogs();
		blog.setU_id(authorId);
		blog.setTitle(title);
		blog.setContent(content);
		blog.setT_id(tagWrapper);
		// 封面策略：显式上传的封面优先（非法地址直接拒绝）；未上传则从正文提取首图，提取结果非法时放弃封面
		String effectiveCover = normalizeCoverImage(coverImage);
		if (effectiveCover == null) {
			String extracted = BlogHtmlUtil.extractFirstImage(content);
			effectiveCover = validateCoverImage(extracted) ? extracted : null;
		}
		blog.setCover_image(effectiveCover);
		return blogMapper.insertBlog(blog) == 1 ? blog.getId().intValue() : 0;
	}

	@Override
	@Transactional
	public int updateBlogWithTagInput(Long id, String title, String content, String tagIds, String newTagNames, String coverImage) {
		TagWrapper tagWrapper = buildTagWrapper(tagIds, newTagNames);
		// 封面处理：null=保留原值，空串=清除封面，非空=校验后设置
		String effectiveCover;
		if (coverImage == null) {
			Blogs existing = blogMapper.getBlogById(id);
			effectiveCover = existing != null ? existing.getCover_image() : null;
		} else if (coverImage.isBlank()) {
			effectiveCover = null;
		} else {
			effectiveCover = normalizeCoverImage(coverImage);
		}
		int result = blogMapper.editBlog(id, title, content, effectiveCover);
		if (result > 0) {
			blogMapper.updateBlogTags(id, tagWrapper);
		}
		return result;
	}

	// 解析已选标签 id 与新标签名：校验、去重、创建缺失标签，汇总为 TagWrapper（需在事务内调用）
	private TagWrapper buildTagWrapper(String tagIds, String newTagNames) {
		Set<Integer> idSet = new LinkedHashSet<>();
		if (tagIds != null && !tagIds.isBlank()) {
			for (String s : tagIds.split(",")) {
				String trimmed = s.trim();
				if (trimmed.isEmpty()) {
					continue;
				}
				try {
					idSet.add(Integer.parseInt(trimmed));
				} catch (NumberFormatException e) {
					throw new IllegalArgumentException("标签参数不合法");
				}
			}
		}
		List<String> newNames = new ArrayList<>();
		Set<String> lowerNames = new LinkedHashSet<>();
		if (newTagNames != null && !newTagNames.isBlank()) {
			for (String name : newTagNames.split(",")) {
				String trimmed = name.trim();
				if (trimmed.isEmpty()) {
					continue;
				}
				validateTagName(trimmed);
				// 新标签名忽略大小写去重，避免同一标签被重复创建
				if (lowerNames.add(trimmed.toLowerCase(Locale.ROOT))) {
					newNames.add(trimmed);
				}
			}
		}
		// 已有 id 与新标签名分别去重后，总数不能超过 10 个
		if (idSet.size() + newNames.size() > 10) {
			throw new IllegalArgumentException("标签最多选择10个");
		}
		// 事务内创建（或复用）新标签并汇总 id
		Set<Integer> tagIdSet = new LinkedHashSet<>(idSet);
		for (String name : newNames) {
			Tag tag = tagService.createOrGetTag(name);
			tagIdSet.add(tag.getId());
		}
		TagWrapper tagWrapper = new TagWrapper();
		tagWrapper.setTagList(new ArrayList<>(tagIdSet));
		return tagWrapper;
	}

	// 标签名校验：1-64 个字符，只允许中英文、数字、空格以及 _ . + # -
	private static void validateTagName(String tagName) {
		if (tagName == null || tagName.isEmpty() || tagName.length() > 64) {
			throw new IllegalArgumentException("标签名长度需在1-64个字符之间");
		}
		if (!TAG_NAME_PATTERN.matcher(tagName).matches()) {
			throw new IllegalArgumentException("标签名包含非法字符");
		}
	}

	// 封面地址校验：空值视为合法（表示不设置封面）；非空必须是 http(s) 链接且长度不超过 512
	private static boolean validateCoverImage(String coverImage) {
		if (coverImage == null || coverImage.isBlank()) {
			return true;
		}
		return coverImage.length() <= 512
				&& (coverImage.startsWith("http://") || coverImage.startsWith("https://"));
	}

	// 封面地址规范化：空值归一为 null，非法地址抛 IllegalArgumentException
	private static String normalizeCoverImage(String coverImage) {
		if (coverImage == null || coverImage.isBlank()) {
			return null;
		}
		String trimmed = coverImage.trim();
		if (!validateCoverImage(trimmed)) {
			throw new IllegalArgumentException("封面地址不合法");
		}
		return trimmed;
	}

	@Override
	public List<Blogs> getBlogsByTagId(Integer tagId) {
		return blogMapper.getBlogsByTagId(tagId);
	}

	@Override
	public int incrementReadCount(Long blogId) {
		return blogMapper.incrementReadCount(blogId);
	}

	@Override
	public int incrementLikeCount(Long blogId) {
		return blogMapper.incrementLikeCount(blogId);
	}

	@Override
	public int decrementLikeCount(Long blogId) {
		return blogMapper.decrementLikeCount(blogId);
	}

    @Override
    public List<BlogBriefVO> searchBlogs(String keyword, LocalDateTime dateFrom, LocalDateTime dateTo, String sortBy, int page, int pageSize) {
        int offset = (page - 1) * pageSize;
        List<BlogBriefVO> list = blogMapper.searchBlogs(keyword, dateFrom, dateTo, sortBy, pageSize, offset);
        BlogHtmlUtil.processBriefs(list);
        return list;
    }

    @Override
    public long countSearchBlogs(String keyword, LocalDateTime dateFrom, LocalDateTime dateTo) {
        return blogMapper.countSearchBlogs(keyword, dateFrom, dateTo);
    }

    @Override
    public List<BlogBriefVO> getUserBlogs(Long userId, String keyword, String sortBy, int page, int pageSize) {
        int offset = (page - 1) * pageSize;
        List<BlogBriefVO> list = blogMapper.getBlogsByUserId(userId, keyword, sortBy, pageSize, offset);
        BlogHtmlUtil.processBriefs(list);
        return list;
    }

    @Override
    public long countUserBlogs(Long userId, String keyword) {
        return blogMapper.countBlogsByUserId(userId, keyword);
    }

    @Override
    public java.util.List<com.murasame.entity.BlogsBin> getUserBins(Long userId) {
        return blogMapper.getUserBins(userId);
    }
}
