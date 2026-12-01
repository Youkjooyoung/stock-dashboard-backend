package com.stock.dashboard.dto;

import java.util.Date;

import lombok.Data;

@Data
public class AdminUserDto {
    private int userId;
    private String email;
    private String name;
    private String nickname;
    private String emailVerified;
    private String accountLocked;
    private String role;
    private Date createdAt;
}
