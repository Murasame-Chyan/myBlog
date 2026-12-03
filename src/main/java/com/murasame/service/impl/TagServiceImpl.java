package com.murasame.service.impl;

import com.murasame.entity.Tag;
import com.murasame.mapper.TagMapper;
import com.murasame.service.TagService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.regex.Pattern;

@Service
public class TagServiceImpl implements TagService {
	// 标签名允许：中英文、数字、下划线、空格以及 . + # -
	private static final Pattern TAG_NAME_PATTERN = Pattern.compile("^[\\p{L}\\p{N}_ .+#-]+$");

	@Resource
	private TagMapper tagMapper;

	@Override
	public List<Tag> getAllTags() {
		return tagMapper.getAllTags();
	}

    @Override
    public Tag getTagById(Integer id) {
        return tagMapper.getTagById(id);
    }

    @Override
    public Tag createOrGetTag(String tagName) {
        String trimmed = tagName == null ? "" : tagName.trim();
        // 标签名长度限制 1-64 个字符（与前端/数据库限制保持一致）
        if (trimmed.isEmpty() || trimmed.length() > 64) {
            throw new IllegalArgumentException("标签名长度需在1-64个字符之间");
        }
        // 只允许常见可读字符，避免标签名出现引号/尖括号等注入风险字符
        if (!TAG_NAME_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("标签名包含非法字符");
        }
        Tag existing = tagMapper.getTagByName(trimmed);
        if (existing != null) {
            return existing;
        }
        Tag tag = new Tag();
        tag.setTagName(trimmed);
        tagMapper.insertTag(tag);
        return tag;
    }
}
