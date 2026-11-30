package com.ljx.mianshiya.controller;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.ljx.mianshiya.common.ErrorCode;
import com.ljx.mianshiya.exception.BusinessException;
import com.ljx.mianshiya.model.dto.user.UserAddRequest;
import com.ljx.mianshiya.model.dto.user.UserUpdateMyRequest;
import com.ljx.mianshiya.model.dto.user.UserUpdateRequest;
import com.ljx.mianshiya.model.entity.User;
import com.ljx.mianshiya.model.vo.LoginUserVO;
import com.ljx.mianshiya.model.vo.UserVO;
import com.ljx.mianshiya.service.UserService;
import com.ljx.mianshiya.service.impl.UserServiceImpl;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.DigestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import static com.ljx.mianshiya.service.impl.UserServiceImpl.SALT;

class UserControllerTest {

    private final UserServiceImpl userService = new UserServiceImpl();

    @Test
    void userSerializationKeepsExistingSessionVersionAndOptionalFields() throws Exception {
        assertEquals(6805105761312683391L,
                java.io.ObjectStreamClass.lookup(User.class).getSerialVersionUID());
        User original = profile("13812345678", "user@example.com", "大四", "实习一年", "Java");
        original.setId(123L);
        User restored = deserializeUser(serializeUser(original));
        assertEquals(original, restored);

        User legacyValues = new User();
        legacyValues.setId(456L);
        User restoredLegacyValues = deserializeUser(serializeUser(legacyValues));
        assertEquals(456L, restoredLegacyValues.getId());
        assertNull(restoredLegacyValues.getPhoneNumber());
        assertNull(restoredLegacyValues.getEmail());
        assertNull(restoredLegacyValues.getGrade());
        assertNull(restoredLegacyValues.getWorkExperience());
        assertNull(restoredLegacyValues.getExpertiseDirection());
    }

    private byte[] serializeUser(User user) throws java.io.IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.io.ObjectOutputStream output = new java.io.ObjectOutputStream(bytes)) {
            output.writeObject(user);
        }
        return bytes.toByteArray();
    }

    private User deserializeUser(byte[] bytes) throws java.io.IOException, ClassNotFoundException {
        try (java.io.ObjectInputStream input = new java.io.ObjectInputStream(
                new java.io.ByteArrayInputStream(bytes))) {
            return (User) input.readObject();
        }
    }

    @Test
    void optionalProfileAcceptsNullEmptyAndValidValues() {
        assertDoesNotThrow(() -> userService.validUserProfile(new User()));
        User user = profile("", "", "", "", "");
        assertDoesNotThrow(() -> userService.validUserProfile(user));
        User validUser = profile("+8613812345678", "user+tag@example.com", repeat('年', 50),
                repeat('工', 512), repeat('方', 512));
        assertDoesNotThrow(() -> userService.validUserProfile(validUser));
    }

    @Test
    void optionalProfileRejectsMalformedContactsAndOversizedFields() {
        for (String phone : Arrays.asList(" ", "12345", "138-1234-5678", "abc123456", repeat('1', 21))) {
            assertInvalid(profile(phone, null, null, null, null));
        }
        for (String email : Arrays.asList(" ", "user@", "user@example", "user name@example.com",
                "user@@example.com", repeat('a', 245) + "@example.com")) {
            assertInvalid(profile(null, email, null, null, null));
        }
        assertInvalid(profile(null, null, repeat('年', 51), null, null));
        assertInvalid(profile(null, null, null, repeat('工', 513), null));
        assertInvalid(profile(null, null, null, null, repeat('方', 513)));
        assertDoesNotThrow(() -> userService.validUserProfile(profile(repeat('1', 20),
                repeat('a', 244) + "@example.com", null, null, null)));
    }

    @Test
    void viewConversionKeepsContactsPrivateAndSupportsLegacyNulls() throws Exception {
        User user = profile("13812345678", "user@example.com", "大四", "实习一年", "Java");
        LoginUserVO loginUserVO = userService.getLoginUserVO(user);
        assertEquals(user.getPhoneNumber(), loginUserVO.getPhoneNumber());
        assertEquals(user.getEmail(), loginUserVO.getEmail());
        assertEquals(user.getGrade(), loginUserVO.getGrade());
        assertEquals(user.getWorkExperience(), loginUserVO.getWorkExperience());
        assertEquals(user.getExpertiseDirection(), loginUserVO.getExpertiseDirection());
        UserVO publicUser = userService.getUserVO(user);
        assertEquals(user.getGrade(), publicUser.getGrade());
        assertEquals(user.getWorkExperience(), publicUser.getWorkExperience());
        assertEquals(user.getExpertiseDirection(), publicUser.getExpertiseDirection());
        assertThrows(NoSuchFieldException.class, () -> UserVO.class.getDeclaredField("phoneNumber"));
        assertThrows(NoSuchFieldException.class, () -> UserVO.class.getDeclaredField("email"));
        assertNull(userService.getLoginUserVO(new User()).getPhoneNumber());
        assertNull(userService.getUserVO(new User()).getGrade());
        for (String field : Arrays.asList("phoneNumber", "email", "grade", "workExperience", "expertiseDirection")) {
            assertEquals(FieldStrategy.NOT_NULL,
                    User.class.getDeclaredField(field).getAnnotation(TableField.class).updateStrategy());
        }
    }

    @Test
    void allProfileRequestTypesCopyFields() {
        User user = profile("13812345678", "user@example.com", "大四", "实习一年", "Java");
        for (Object dto : Arrays.asList(new UserAddRequest(), new UserUpdateRequest(), new UserUpdateMyRequest())) {
            BeanUtils.copyProperties(user, dto);
            User copy = new User();
            BeanUtils.copyProperties(dto, copy);
            assertEquals(user.getPhoneNumber(), copy.getPhoneNumber());
            assertEquals(user.getEmail(), copy.getEmail());
            assertEquals(user.getGrade(), copy.getGrade());
            assertEquals(user.getWorkExperience(), copy.getWorkExperience());
            assertEquals(user.getExpertiseDirection(), copy.getExpertiseDirection());
        }
    }

    @Test
    void profileUpdatesValidateAndUseAuthenticatedUserId() {
        UserService service = mock(UserService.class);
        UserController controller = new UserController();
        ReflectionTestUtils.setField(controller, "userService", service);
        User loginUser = new User();
        loginUser.setId(7L);
        when(service.getLoginUser(null)).thenReturn(loginUser);
        when(service.updateById(any(User.class))).thenReturn(true);
        doAnswer(invocation -> {
            userService.validUserProfile(invocation.getArgument(0));
            return null;
        }).when(service).validUserProfile(any(User.class));

        UserUpdateMyRequest myRequest = new UserUpdateMyRequest();
        BeanUtils.copyProperties(profile("", "", "", "", ""), myRequest);
        controller.updateMyUser(myRequest, null);
        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(service).updateById(userCaptor.capture());
        assertEquals(7L, userCaptor.getValue().getId());
        assertEquals("", userCaptor.getValue().getPhoneNumber());
        assertEquals("", userCaptor.getValue().getEmail());
        assertEquals("", userCaptor.getValue().getGrade());
        assertEquals("", userCaptor.getValue().getWorkExperience());
        assertEquals("", userCaptor.getValue().getExpertiseDirection());

        clearInvocations(service);
        UserUpdateRequest adminRequest = new UserUpdateRequest();
        adminRequest.setId(8L);
        adminRequest.setGrade(repeat('年', 51));
        assertThrows(BusinessException.class, () -> controller.updateUser(adminRequest, null));
        myRequest.setEmail("invalid");
        assertThrows(BusinessException.class, () -> controller.updateMyUser(myRequest, null));
        UserAddRequest addRequest = new UserAddRequest();
        addRequest.setPhoneNumber("invalid");
        assertThrows(BusinessException.class, () -> controller.addUser(addRequest, null));
        verify(service, never()).updateById(any(User.class));
        verify(service, never()).save(any(User.class));
    }

    private void assertInvalid(User user) {
        BusinessException exception = assertThrows(BusinessException.class, () -> userService.validUserProfile(user));
        assertEquals(ErrorCode.PARAMS_ERROR.getCode(), exception.getCode());
    }

    private User profile(String phone, String email, String grade, String experience, String direction) {
        User user = new User();
        user.setPhoneNumber(phone);
        user.setEmail(email);
        user.setGrade(grade);
        user.setWorkExperience(experience);
        user.setExpertiseDirection(direction);
        return user;
    }

    private String repeat(char value, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, value);
        return new String(chars);
    }

    @Test
    void addUser() {
        String defaultPassword = "12345678";
        String encryptPassword = DigestUtils.md5DigestAsHex((SALT + defaultPassword).getBytes());
        System.out.println(encryptPassword);
    }
}